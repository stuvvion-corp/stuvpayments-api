<?php

namespace Stuvvion\Bagisto\Http;

use Illuminate\Http\Request;
use Illuminate\Routing\Controller;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Http;
use Illuminate\Support\Facades\Log;
use Stuvvion\Bagisto\Protocol;
use Webkul\Checkout\Facades\Cart;
use Webkul\Sales\Repositories\InvoiceRepository;
use Webkul\Sales\Repositories\OrderCommentRepository;
use Webkul\Sales\Repositories\OrderRepository;
use Webkul\Sales\Transformers\OrderResource;

class PaymentController extends Controller
{
    public function __construct(
        protected OrderRepository $orders,
        protected InvoiceRepository $invoices,
        protected OrderCommentRepository $comments,
    ) {}

    /**
     * Crea el cobro y, si se pudo, el pedido en "pendiente de pago". Se confirma solo con el aviso firmado, así que el pedido tiene
     * que existir aunque el comprador nunca vuelva a la tienda.
     */
    public function redirect()
    {
        $cart = Cart::getCart();

        if (! $cart || $cart->payment?->method !== 'stuvvion') {
            return $this->fail('Vuelve a elegir el medio de pago.');
        }

        Cart::collectTotals();
        $data = (new OrderResource($cart))->jsonSerialize();
        $vat = Protocol::vatPercent($cart);

        if ($vat === null) {
            return $this->fail('Este pedido mezcla productos con distinto IVA. Sepáralos en dos pedidos.');
        }

        $cents = Protocol::cents($cart->grand_total);
        $billing = $cart->billing_address;
        $name = trim(($billing->first_name ?? '').' '.($billing->last_name ?? '')) ?: 'Cliente';
        $charge = [
            'payerName' => mb_substr($name, 0, 100),
            'payerEmail' => $cart->customer_email,
            'concept' => mb_substr('Compra en '.core()->getCurrentChannel()->name, 0, 200),
            'amountCents' => $cents,
            'vatPercent' => $vat,
            'returnUrl' => str_starts_with($return = route('stuvvion.return'), 'https://') ? $return : null,
            'buyer' => Protocol::buyer((string) ($billing->vat_id ?? ''), $name, (string) ($billing->company_name ?? ''), (string) ($billing->address ?? '')),
        ];
        // La huella distingue los intentos: los mismos datos devuelven el mismo cobro y, si cambian, se crea otro.
        $print = substr(hash('sha256', json_encode($charge)), 0, 8);
        $charge['reference'] = 'BG-'.$cart->id.'-'.$print;

        try {
            $response = Http::timeout(20)->withHeaders([
                'X-Api-Key' => $this->config('api_key'),
                'Idempotency-Key' => 'bagisto-'.$cart->id.'-'.$print,
            ])->post(rtrim($this->config('api_url') ?: 'https://payments.stuvvion.com', '/').'/api/v1/obligations', $charge);
        } catch (\Throwable $e) {
            report($e);
            $response = null;
        }

        if (! $response || $response->status() !== 201 || ! $response->json('paymentUrl')) {
            Log::error('stuvvion: no se pudo crear el cobro (HTTP '.($response?->status() ?? 0).')');

            return $this->fail($response?->status() === 400
                ? 'Revisa tus datos: el correo y la cédula o RUC (puede ser obligatorio para la factura).'
                : 'No pudimos iniciar el pago. Inténtalo de nuevo en unos minutos.');
        }

        $data['payment']['additional'] = ['stuvvion_obligation' => $response->json('id'), 'stuvvion_cents' => $cents];
        $order = $this->orders->create($data);
        Cart::deActivateCart();
        session()->put('stuvvion_order', $order->id);

        return redirect()->away($response->json('paymentUrl'));
    }

    /** Volver no confirma nada: solo enseña el pedido. */
    public function back()
    {
        $order = session('stuvvion_order');

        if (! $order) {
            return redirect()->route('shop.home.index');
        }

        session()->flash('order_id', $order);

        return redirect()->route('shop.checkout.onepage.success');
    }

    /** Lo único que confirma un pago. */
    public function webhook(Request $request)
    {
        $body = $request->getContent();

        if (! Protocol::signatureOk((string) $this->config('secret'), (string) $request->header('Stuvpayments-Signature'), $body, time())) {
            return response('', 401);
        }

        $event = json_decode($body, true);
        $data = $event['data'] ?? [];

        if (empty($data['obligationId'])) {
            return response('', 200); // Aviso de prueba.
        }

        $id = DB::table('order_payment')->where('method', 'stuvvion')->where('additional->stuvvion_obligation', $data['obligationId'])->value('order_id');

        if (! $id) {
            return response('', 200); // Un cobro que no salió de esta tienda.
        }

        // El mismo aviso puede llegar dos veces a la vez: se bloquea el pedido para no facturarlo dos veces.
        DB::transaction(function () use ($id, $event, $data) {
            DB::table('orders')->where('id', $id)->lockForUpdate()->first();
            $this->apply($this->orders->find($id), $event['type'] ?? '', $data);
        });

        return response('', 200);
    }

    private function apply($order, string $type, array $data): void
    {
        if ($type === 'charge.refunded') {
            $this->note($order, 'El pago se devolvió en STUVVION Payments. Registra el reembolso del pedido.');

            return;
        }

        if ($type !== 'charge.paid' || $order->invoices()->exists()) {
            return;
        }

        if ((int) $data['amountCents'] !== (int) ($order->payment->additional['stuvvion_cents'] ?? -1)) {
            $this->note($order, 'STUVVION: el importe pagado no coincide con el pedido. Revísalo antes de entregar.');

            return;
        }

        if (! $order->canInvoice()) {
            $this->note($order, 'STUVVION: llegó un pago de un pedido cancelado o cerrado. Revísalo y devuélvelo.');

            return;
        }

        $items = [];

        foreach ($order->items as $item) {
            $items[$item->id] = $item->qty_to_invoice;
        }

        $this->invoices->create(['order_id' => $order->id, 'invoice' => ['items' => $items]]);
        $this->orders->update(['status' => 'processing'], $order->id);
    }

    private function note($order, string $text): void
    {
        if (! $order->comments()->where('comment', $text)->exists()) {
            $this->comments->create(['order_id' => $order->id, 'comment' => $text, 'customer_notified' => false]);
        }
    }

    private function config(string $field)
    {
        return core()->getConfigData('sales.payment_methods.stuvvion.'.$field);
    }

    private function fail(string $message)
    {
        session()->flash('error', $message);

        return redirect()->route('shop.checkout.cart.index');
    }
}

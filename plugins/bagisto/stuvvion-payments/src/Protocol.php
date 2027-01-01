<?php

namespace Stuvvion\Bagisto;

/** Reglas del protocolo, sin Bagisto, para poder probarlas solas. */
class Protocol
{
    /** `t=<segundos>,v1=<hex de HMAC-SHA256(secreto, "<t>.<cuerpo>")>`. Rechaza avisos de hace más de cinco minutos. */
    public static function signatureOk(string $secret, string $header, string $body, int $now): bool
    {
        if ($secret === '' || ! preg_match('/^t=(\d+),v1=([0-9a-f]{64})$/', trim($header), $m)) {
            return false;
        }

        return abs($now - (int) $m[1]) <= 300 && hash_equals(hash_hmac('sha256', $m[1].'.'.$body, $secret), $m[2]);
    }

    public static function cents($amount): int
    {
        return (int) round((float) $amount * 100);
    }

    /** El cobro admite un solo porcentaje de IVA. null si el carrito (productos y envío) mezcla tarifas. */
    public static function vatPercent($cart): ?float
    {
        $rates = [];

        foreach ($cart->items as $item) {
            if ((float) $item->total > 0) {
                $rates[(string) round(100 * (float) $item->tax_amount / (float) $item->total)] = true;
            }
        }

        $shipping = $cart->selected_shipping_rate;

        if ($shipping && (float) $shipping->price > 0) {
            $rates[(string) round(100 * (float) ($shipping->tax_amount ?? 0) / (float) $shipping->price)] = true;
        }

        return count($rates) > 1 ? null : (float) (array_key_first($rates) ?? 0);
    }

    /** A nombre de quién va la factura, o null para consumidor final. El servidor valida el número. */
    public static function buyer(string $id, string $name, string $company, string $address): ?array
    {
        $id = strtoupper(preg_replace('/[\s-]/', '', $id));

        if ($id === '') {
            return null;
        }

        $type = preg_match('/^\d{13}$/', $id) ? 'RUC' : (preg_match('/^\d{10}$/', $id) ? 'CEDULA' : 'PASSPORT');
        $name = trim($type === 'RUC' && trim($company) !== '' ? $company : $name);

        return ['idType' => $type, 'idNumber' => $id, 'name' => mb_substr($name ?: 'Cliente', 0, 100), 'address' => mb_substr(trim($address), 0, 200) ?: null];
    }
}

<?php
// php plugins/woocommerce/tests/run.php — sin WordPress: las funciones de WordPress y WooCommerce se sustituyen.
define( 'ABSPATH', __DIR__ );
$options = array( 'secret' => 'whsec_x' );
class WC_Payment_Gateway {
	public function init_settings() {}
	public function get_option( $k ) { global $options; return $options[ $k ] ?? ''; }
}
function add_action() {}
function esc_url( $u ) { return $u; }
function WC() { return new class { public function api_request_url( $x ) { return 'https://t/wc-api/' . $x; } }; }
$order = new class {
	public $status = 'pending';
	public $paid = null;
	public $meta = array( '_stuvvion_cents' => 700 );
	public $notes = array();
	public function is_paid() { return null !== $this->paid; }
	public function get_meta( $k ) { return $this->meta[ $k ] ?? ''; }
	public function update_meta_data( $k, $v ) { $this->meta[ $k ] = $v; }
	public function add_order_note( $n ) { $this->notes[] = $n; }
	public function save() {}
	public function payment_complete( $id ) { $this->paid = $id; }
	public function update_status( $s ) { $this->status = $s; }
	public function has_status( $s ) { return $this->status === $s; }
};
function wc_get_orders( $q ) { global $order; return in_array( $q['meta_value'], array( 'o1', 'o2' ), true ) ? array( $order ) : array(); }

require __DIR__ . '/../stuvvion-payments/includes/protocol.php';
require __DIR__ . '/../stuvvion-payments/includes/class-stuvvion-gateway.php';

function check( $ok, $what ) { if ( ! $ok ) { fwrite( STDERR, "FALLA: $what\n" ); exit( 1 ); } }
function notice( $type, $cents, $obligation = 'o1' ) {
	return json_encode( array( 'id' => '1', 'type' => $type, 'data' => array( 'obligationId' => $obligation, 'paymentId' => 'p1', 'amountCents' => $cents ) ) );
}
function sign( $body, $t = 1000 ) { return "t=$t,v1=" . hash_hmac( 'sha256', "$t.$body", 'whsec_x' ); }

$g    = new Stuvvion_Gateway();
$paid = notice( 'charge.paid', 700 );
check( 401 === $g->apply( $paid, 'nada', 1000 ), 'sin firma' );
check( 401 === $g->apply( $paid . ' ', sign( $paid ), 1000 ), 'cuerpo alterado' );
check( 401 === $g->apply( $paid, sign( $paid ), 2000 ), 'aviso viejo' );
check( 200 === $g->apply( notice( 'charge.paid', 700, 'otro' ), sign( notice( 'charge.paid', 700, 'otro' ) ), 1000 ) && ! $order->is_paid(), 'pedido ajeno' );
check( 200 === $g->apply( notice( 'charge.paid', 1 ), sign( notice( 'charge.paid', 1 ) ), 1000 ) && ! $order->is_paid() && 'on-hold' === $order->status, 'importe distinto' );
check( 200 === $g->apply( $paid, sign( $paid ), 1000 ) && 'p1' === $order->paid, 'pago' );
$send = function ( $type, $obligation = 'o1' ) use ( $g ) { $b = notice( $type, 700, $obligation ); return $g->apply( $b, sign( $b ), 1000 ); };
$order->notes = array();
check( 200 === $send( 'charge.paid' ) && ! $order->notes, 'aviso repetido' );
$send( 'charge.paid', 'o2' );
$send( 'charge.paid', 'o2' );
check( 1 === count( $order->notes ) && 0 === strpos( $order->notes[0], 'POSIBLE DOBLE PAGO' ), 'doble pago, una sola nota' );
check( 200 === $send( 'charge.refunded', 'o2' ) && 'refunded' !== $order->status, 'devolver el sobrante no devuelve el pedido' );
check( 200 === $g->apply( notice( 'charge.refunded', 700 ), sign( notice( 'charge.refunded', 700 ) ), 1000 ) && 'refunded' === $order->status, 'devolución' );
check( 1150 === stuvvion_cents( '11.50' ), 'centavos' );
check( 15.0 === stuvvion_vat_percent( array( array( 10, 1.5 ), array( 0.33, 0.05 ) ) ), 'una tarifa' );
check( 0.0 === stuvvion_vat_percent( array( array( 10, 0 ) ) ), 'sin IVA' );
check( null === stuvvion_vat_percent( array( array( 10, 1.5 ), array( 10, 0 ) ) ), 'tarifas mezcladas' );
check( null === stuvvion_buyer( ' ', 'Ana', '', '' ), 'consumidor final' );
check( 'CEDULA' === stuvvion_buyer( '171003406-5', 'Ana', 'Acme', '' )['idType'], 'cédula' );
check( 'Acme' === stuvvion_buyer( '1790012345001', 'Ana', 'Acme', 'Quito' )['name'], 'RUC a nombre de la empresa' );
echo "OK\n";

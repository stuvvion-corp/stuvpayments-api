<?php
defined( 'ABSPATH' ) || exit;

class Stuvvion_Gateway extends WC_Payment_Gateway {

	public function __construct() {
		$this->id                 = 'stuvvion';
		$this->method_title       = 'STUVVION Payments';
		$this->method_description = 'Tarjeta de crédito o débito en la página de pago de STUVVION Payments. En STUVVION, registra como dirección de avisos: '
			. esc_url( WC()->api_request_url( 'stuvvion_payments' ) );
		$this->supports           = array( 'products' );
		$this->init_form_fields();
		$this->init_settings();
		$this->title       = $this->get_option( 'title' );
		$this->description = $this->get_option( 'description' );
		add_action( 'woocommerce_update_options_payment_gateways_' . $this->id, array( $this, 'process_admin_options' ) );
	}

	public function init_form_fields() {
		$this->form_fields = array(
			'enabled'     => array( 'title' => 'Activar', 'type' => 'checkbox', 'label' => 'Ofrecer este medio de pago', 'default' => 'no' ),
			'title'       => array( 'title' => 'Nombre', 'type' => 'text', 'default' => 'Tarjeta de crédito o débito' ),
			'description' => array( 'title' => 'Descripción', 'type' => 'textarea', 'default' => 'Pagas en una página segura y vuelves a la tienda.' ),
			'api_url'     => array( 'title' => 'Dirección de la API', 'type' => 'text', 'default' => 'https://payments.stuvvion.com' ),
			'api_key'     => array( 'title' => 'Clave de API', 'type' => 'password', 'description' => 'Se crea en la app, en Conexiones.' ),
			'secret'      => array( 'title' => 'Secreto de los avisos', 'type' => 'password', 'description' => 'Se muestra una vez al registrar la dirección de avisos.' ),
		);
	}

	public function is_available() {
		return parent::is_available() && 'USD' === get_woocommerce_currency() && $this->get_option( 'api_key' ) && $this->get_option( 'secret' );
	}

	public function process_payment( $order_id ) {
		$order = wc_get_order( $order_id );
		$lines = array();
		foreach ( $order->get_items( array( 'line_item', 'shipping', 'fee' ) ) as $item ) {
			$lines[] = array( $item->get_total(), $item->get_total_tax() );
		}
		$vat = stuvvion_vat_percent( $lines );
		if ( null === $vat ) {
			return $this->fail( 'Este pedido mezcla productos con distinto IVA. Sepáralos en dos pedidos.' );
		}
		$cents    = stuvvion_cents( $order->get_total() );
		$return   = $this->get_return_url( $order );
		$response = wp_remote_post(
			untrailingslashit( $this->get_option( 'api_url' ) ) . '/api/v1/obligations',
			array(
				'timeout' => 20,
				'headers' => array(
					'Content-Type'    => 'application/json',
					'X-Api-Key'       => $this->get_option( 'api_key' ),
					// Repetir el mismo pedido por el mismo total devuelve el mismo cobro.
					'Idempotency-Key' => substr( $order->get_order_key() . '-' . $cents, 0, 100 ),
				),
				'body'    => wp_json_encode( array(
					'reference'   => 'WC-' . $order->get_order_number(),
					'payerName'   => mb_substr( trim( $order->get_formatted_billing_full_name() ) ?: 'Cliente', 0, 100 ),
					'payerEmail'  => $order->get_billing_email(),
					'concept'     => mb_substr( 'Pedido ' . $order->get_order_number() . ' en ' . get_bloginfo( 'name' ), 0, 200 ),
					'amountCents' => $cents,
					'vatPercent'  => $vat,
					'returnUrl'   => 0 === strpos( $return, 'https://' ) && strlen( $return ) <= 500 ? $return : null,
				) ),
			)
		);
		$body = is_wp_error( $response ) ? null : json_decode( wp_remote_retrieve_body( $response ), true );
		if ( 201 !== (int) wp_remote_retrieve_response_code( $response ) || empty( $body['paymentUrl'] ) ) {
			wc_get_logger()->error( 'No se pudo crear el cobro del pedido ' . $order_id, array( 'source' => 'stuvvion' ) );
			return $this->fail( 'No pudimos iniciar el pago. Inténtalo de nuevo en unos minutos.' );
		}
		$order->update_meta_data( '_stuvvion_obligation', $body['id'] );
		$order->update_meta_data( '_stuvvion_cents', $cents );
		$order->update_status( 'pending', 'Esperando el pago en STUVVION Payments.' );
		$order->save();
		return array( 'result' => 'success', 'redirect' => $body['paymentUrl'] );
	}

	private function fail( $message ) {
		wc_add_notice( $message, 'error' );
		return array( 'result' => 'failure' );
	}

	/** Lo único que confirma un pago: el aviso firmado. Volver a la tienda no confirma nada. */
	public function webhook() {
		$body   = file_get_contents( 'php://input' );
		$header = isset( $_SERVER['HTTP_STUVPAYMENTS_SIGNATURE'] ) ? (string) $_SERVER['HTTP_STUVPAYMENTS_SIGNATURE'] : '';
		status_header( $this->apply( $body, $header, time() ) );
		exit;
	}

	/** Devuelve el código HTTP de la respuesta. */
	public function apply( $body, $header, $now ) {
		if ( ! stuvvion_signature_ok( (string) $this->get_option( 'secret' ), $header, $body, $now ) ) {
			return 401;
		}
		$event = json_decode( $body, true );
		$data  = $event['data'] ?? array();
		if ( empty( $data['obligationId'] ) ) {
			return 200; // Aviso de prueba.
		}
		$orders = wc_get_orders( array( 'limit' => 1, 'meta_key' => '_stuvvion_obligation', 'meta_value' => $data['obligationId'] ) );
		if ( ! $orders ) {
			return 200; // Un cobro que no salió de esta tienda.
		}
		$order = $orders[0];
		if ( 'charge.paid' === $event['type'] && ! $order->is_paid() ) {
			if ( (int) $data['amountCents'] === (int) $order->get_meta( '_stuvvion_cents' ) ) {
				$order->payment_complete( $data['paymentId'] );
			} else {
				$order->update_status( 'on-hold', 'El importe pagado no coincide con el pedido.' );
			}
		} elseif ( 'charge.refunded' === $event['type'] && ! $order->has_status( 'refunded' ) ) {
			$order->update_status( 'refunded', 'Pago devuelto en STUVVION Payments.' );
		}
		return 200;
	}
}

<?php
/**
 * Plugin Name: STUVVION Payments para WooCommerce
 * Description: Cobra los pedidos con tarjeta en la página de pago de STUVVION Payments. La tienda no toca datos de tarjeta.
 * Version: 1.0.0
 * Requires Plugins: woocommerce
 * Requires PHP: 7.4
 */

defined( 'ABSPATH' ) || exit;

require_once __DIR__ . '/includes/protocol.php';

add_action( 'before_woocommerce_init', function () {
	if ( class_exists( \Automattic\WooCommerce\Utilities\FeaturesUtil::class ) ) {
		\Automattic\WooCommerce\Utilities\FeaturesUtil::declare_compatibility( 'custom_order_tables', __FILE__, true );
	}
} );

add_action( 'plugins_loaded', function () {
	if ( ! class_exists( 'WC_Payment_Gateway' ) ) {
		return;
	}
	require_once __DIR__ . '/includes/class-stuvvion-gateway.php';
	add_filter( 'woocommerce_payment_gateways', function ( $gateways ) {
		$gateways[] = 'Stuvvion_Gateway';
		return $gateways;
	} );
	add_action( 'woocommerce_api_stuvvion_payments', function () {
		( new Stuvvion_Gateway() )->webhook();
	} );
} );

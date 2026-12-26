<?php
/**
 * Plugin Name: STUVVION Payments para WooCommerce
 * Description: Cobra los pedidos con tarjeta en la página de pago de STUVVION Payments. La tienda no toca datos de tarjeta.
 * Version: 1.1.0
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

// Cédula o RUC para la factura. En la página de pago clásica y en la de bloques (WooCommerce 8.9 o superior).
add_filter( 'woocommerce_billing_fields', function ( $fields ) {
	$fields['billing_stuvvion_id'] = array( 'label' => 'Cédula o RUC (para la factura)', 'required' => false, 'class' => array( 'form-row-wide' ), 'priority' => 25 );
	return $fields;
} );
add_action( 'woocommerce_init', function () {
	if ( function_exists( 'woocommerce_register_additional_checkout_field' ) ) {
		woocommerce_register_additional_checkout_field( array(
			'id'       => 'stuvvion/id-number',
			'label'    => 'Cédula o RUC (para la factura)',
			'location' => 'contact',
			'required' => false,
		) );
	}
} );

add_action( 'woocommerce_blocks_payment_method_type_registration', function ( $registry ) {
	require_once __DIR__ . '/includes/class-stuvvion-blocks.php';
	$registry->register( new Stuvvion_Blocks( __FILE__ ) );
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

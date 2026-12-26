<?php
defined( 'ABSPATH' ) || exit;

/** El medio de pago en la página de pago de bloques. */
final class Stuvvion_Blocks extends \Automattic\WooCommerce\Blocks\Payments\Integrations\AbstractPaymentMethodType {
	protected $name = 'stuvvion';
	private $plugin;

	public function __construct( $plugin ) {
		$this->plugin = $plugin;
	}

	public function initialize() {
		$this->settings = get_option( 'woocommerce_stuvvion_settings', array() );
	}

	public function is_active() {
		return ( new Stuvvion_Gateway() )->is_available();
	}

	public function get_payment_method_script_handles() {
		wp_register_script( 'stuvvion-blocks', plugins_url( 'assets/blocks.js', $this->plugin ), array( 'wc-blocks-registry', 'wc-settings', 'wp-element' ), '1.1.0', true );
		return array( 'stuvvion-blocks' );
	}

	public function get_payment_method_data() {
		return array( 'title' => $this->get_setting( 'title' ), 'description' => $this->get_setting( 'description' ) );
	}
}

<?php
/** Reglas del protocolo, sin WordPress, para poder probarlas solas. */

/** Stuvpayments-Signature: t=<segundos>,v1=<hex de HMAC-SHA256(secreto, "<t>.<cuerpo>")>. Rechaza avisos de hace más de cinco minutos. */
function stuvvion_signature_ok( string $secret, string $header, string $body, int $now ): bool {
	if ( '' === $secret || ! preg_match( '/^t=(\d+),v1=([0-9a-f]{64})$/', trim( $header ), $m ) ) {
		return false;
	}
	return abs( $now - (int) $m[1] ) <= 300 && hash_equals( hash_hmac( 'sha256', $m[1] . '.' . $body, $secret ), $m[2] );
}

function stuvvion_cents( $amount ): int {
	return (int) round( (float) $amount * 100 );
}

/** A nombre de quién va la factura, o null para consumidor final. El servidor valida el número. */
function stuvvion_buyer( string $id, string $name, string $company, string $address ): ?array {
	$id = strtoupper( preg_replace( '/[\s-]/', '', $id ) );
	if ( '' === $id ) {
		return null;
	}
	$type = preg_match( '/^\d{13}$/', $id ) ? 'RUC' : ( preg_match( '/^\d{10}$/', $id ) ? 'CEDULA' : 'PASSPORT' );
	$name = trim( 'RUC' === $type && '' !== trim( $company ) ? $company : $name );
	return array( 'idType' => $type, 'idNumber' => $id, 'name' => mb_substr( $name ?: 'Cliente', 0, 100 ), 'address' => mb_substr( trim( $address ), 0, 200 ) ?: null );
}

/**
 * El cobro admite un solo porcentaje de IVA y la factura sale de él. $lines: lista de [neto, impuesto] de cada línea del pedido.
 * Devuelve null si el pedido mezcla tarifas, para no facturar mal.
 */
function stuvvion_vat_percent( array $lines ): ?float {
	$rates = array();
	foreach ( $lines as list( $net, $tax ) ) {
		if ( (float) $net <= 0 ) {
			continue;
		}
		// Se redondea a enteros: en líneas de pocos centavos el redondeo del impuesto mueve los decimales.
		$rates[ (string) round( 100 * (float) $tax / (float) $net ) ] = true;
	}
	return count( $rates ) > 1 ? null : (float) ( array_key_first( $rates ) ?? 0 );
}

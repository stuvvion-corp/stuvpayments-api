// Registra el medio de pago en la página de pago de bloques. Sin paso de compilación.
( function () {
	var data = window.wc.wcSettings.getSetting( 'stuvvion_data', {} );
	var el = window.wp.element.createElement;
	var title = data.title || 'Tarjeta de crédito o débito';
	var content = el( 'div', null, data.description || '' );
	window.wc.wcBlocksRegistry.registerPaymentMethod( {
		name: 'stuvvion',
		label: el( 'span', null, title ),
		ariaLabel: title,
		content: content,
		edit: content,
		canMakePayment: function () { return true; },
		supports: { features: [ 'products' ] },
	} );
} )();

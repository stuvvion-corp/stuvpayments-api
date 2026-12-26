# STUVVION Payments para WooCommerce

1. Comprime la carpeta `stuvvion-payments` en un .zip y súbela en WordPress › Plugins › Añadir.
2. En la app de STUVVION Payments, en **Conexiones**, crea una clave de API.
3. En WooCommerce › Ajustes › Pagos › STUVVION Payments, copia la dirección de avisos que aparece, regístrala en **Conexiones** y pega aquí la clave y el secreto.
4. Haz un pedido de prueba con la cuenta de Nuvei en ambiente de pruebas.

La tienda debe usar USD y `https`. Un pedido no puede mezclar tarifas de IVA. La organización solo tiene una dirección de avisos: una tienda por organización, y no junto a otro sistema que reciba los avisos.

Funciona en la página de pago clásica y en la de bloques. Añade un campo opcional "Cédula o RUC" para la factura; en la de bloques hace falta WooCommerce 8.9 o superior. Si la organización exige identificar al cliente y el campo va vacío, se pide completarlo.

Si el pedido cambia entre dos intentos se crea otro cobro y el anterior sigue abierto en la app; cancélalo allí.

Probado con `php tests/run.php`, con las funciones de WordPress sustituidas. **Falta probarlo en una tienda real.**

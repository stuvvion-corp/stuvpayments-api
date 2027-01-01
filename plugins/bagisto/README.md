# STUVVION Payments para Bagisto (2.3)

El comprador paga en la página de STUVVION Payments con la pasarela que el comercio conectó. El pedido queda "pendiente de pago" y pasa a "en proceso", con su factura, cuando llega el aviso firmado.

## Instalar

1. Copia `stuvvion-payments` a `packages/stuvvion-payments` de tu Bagisto y ejecuta:
   ```
   composer config repositories.stuvvion path packages/stuvvion-payments
   composer require stuvvion/bagisto-payments:@dev
   php artisan optimize:clear
   ```
2. En STUVVION Payments, en **Conexiones**, crea una clave de API y registra como dirección de avisos `https://tu-tienda/stuvvion/webhook`. Guarda el secreto que muestra.
3. En Bagisto, **Configurar → Ventas → Métodos de pago → STUVVION Payments**: actívalo y pega la clave y el secreto.

## Límites

- La tienda debe cobrar en USD y usar https.
- Un pedido no puede mezclar tarifas de IVA.
- Una devolución hecha en STUVVION Payments deja una nota en el pedido; el reembolso de Bagisto se registra a mano.
- La cédula o RUC para la factura se toma del campo "VAT ID" de la dirección de facturación.

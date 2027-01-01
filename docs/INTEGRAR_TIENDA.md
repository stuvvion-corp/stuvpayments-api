# Cobrar desde tu tienda o sistema

Para tiendas hechas a medida (también con ayuda de una IA). Si usas StuvCommerce, [WooCommerce](../plugins/woocommerce/README.md) o [Bagisto](../plugins/bagisto/README.md), no necesitas programar.

## Antes de empezar

En STUVVION Payments:

1. En **Integraciones**, conecta tu pasarela (Nuvei, PlacetoPay, PayPal o Stripe).
2. En **Conexiones**, crea una clave de API.
3. En **Conexiones**, registra la dirección https donde tu sistema recibirá los avisos. Guarda el secreto: se muestra una sola vez.

La clave y el secreto van solo en tu servidor, en variables de entorno. Nunca en el navegador, en una app móvil ni en el repositorio.

## 1. Crear el cobro

```
curl -X POST https://payments.stuvvion.com/api/v1/obligations \
  -H "X-Api-Key: $STUVVION_API_KEY" \
  -H "Idempotency-Key: pedido-1001-intento-1" \
  -H "Content-Type: application/json" \
  -d '{"reference":"PEDIDO-1001","payerName":"Ana Paz","payerEmail":"ana@example.com","concept":"Pedido 1001","amountCents":2300,"vatPercent":15,"returnUrl":"https://mitienda.com/gracias?pedido=1001"}'
```

- `amountCents`: total en centavos de USD, con IVA. Calcúlalo en tu servidor, nunca con un valor que mande el navegador.
- `vatPercent`: un solo porcentaje por cobro.
- `Idempotency-Key`: de 8 a 100 caracteres. Repetir la petición con la misma clave y los mismos datos devuelve el mismo cobro.
- `reference`: única, hasta 60 caracteres.

La respuesta `201` trae `id` y `paymentUrl`. Guarda el `id` junto a tu pedido y lleva al comprador a `paymentUrl`.

## 2. Confirmar el pago

**Volver a tu tienda no confirma nada.** Solo confirma el aviso firmado que llega a tu servidor:

```
Stuvpayments-Signature: t=<segundos>,v1=<hex de HMAC-SHA256(secreto, "<t>.<cuerpo>")>

{"id":"…","type":"charge.paid","data":{"obligationId":"…","reference":"PEDIDO-1001","paymentId":"…","amountCents":2300,"channel":"CARD"}}
```

Tu servidor debe:

1. Calcular la firma sobre el cuerpo **tal como llegó**, sin volver a serializarlo, y compararla en tiempo constante.
2. Rechazar un `t` con más de cinco minutos.
3. Buscar el pedido por `obligationId` y comprobar que `amountCents` es el total del pedido.
4. No entregar dos veces: el mismo aviso puede repetirse.
5. Responder `2xx` en menos de 10 segundos.

`type` es `charge.paid`, `charge.refunded` o `test`.

### Node (Express)

```js
const crypto = require('node:crypto')

app.post('/avisos/stuvvion', express.raw({ type: '*/*' }), async (req, res) => {
  const m = /^t=(\d+),v1=([0-9a-f]{64})$/.exec(req.get('Stuvpayments-Signature') || '')
  const expected = m && crypto.createHmac('sha256', process.env.STUVVION_SECRET).update(`${m[1]}.`).update(req.body).digest('hex')
  if (!m || Math.abs(Date.now() / 1000 - m[1]) > 300 || !crypto.timingSafeEqual(Buffer.from(expected), Buffer.from(m[2]))) return res.sendStatus(401)
  const event = JSON.parse(req.body)
  // marca el pedido aquí, una sola vez
  res.sendStatus(200)
})
```

### PHP

```php
$body = file_get_contents('php://input');
$ok = preg_match('/^t=(\d+),v1=([0-9a-f]{64})$/', $_SERVER['HTTP_STUVPAYMENTS_SIGNATURE'] ?? '', $m)
    && abs(time() - $m[1]) <= 300
    && hash_equals(hash_hmac('sha256', "$m[1].$body", getenv('STUVVION_SECRET')), $m[2]);
if (!$ok) { http_response_code(401); exit; }
```

### Python

```python
import hashlib, hmac, os, re, time

def firma_valida(header: str, body: bytes) -> bool:
    m = re.fullmatch(r"t=(\d+),v1=([0-9a-f]{64})", header or "")
    if not m or abs(time.time() - int(m[1])) > 300:
        return False
    expected = hmac.new(os.environ["STUVVION_SECRET"].encode(), m[1].encode() + b"." + body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, m[2])
```

## 3. Consultar

`GET /api/v1/obligations?reference=PEDIDO-1001` devuelve el cobro con su `status`: `PENDING`, `PAID`, `CANCELLED` o `REFUNDED`. Úsalo si un aviso se perdió. La clave de API no anula ni reembolsa: eso se hace en la app.

## Si programas con una IA

Copia este documento completo en la conversación y pide:

> Integra los cobros de STUVVION Payments en mi tienda siguiendo esta guía al pie de la letra. El total se calcula en el servidor. La clave y el secreto se leen de variables de entorno y nunca llegan al navegador. El pedido solo se marca pagado al recibir el aviso con firma válida e importe igual. Añade pruebas para una firma inválida, un aviso repetido y un importe distinto.

Después revisa esos tres casos tú mismo, con un cobro de pruebas, antes de cobrar dinero real.

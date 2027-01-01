# stuvpayments-api

STUVVION PAYMENTS. El primer producto es **STUV COLLECT**; los siguientes se añaden como módulos nuevos y reutilizan los comunes.

API y página de pago de STUVVION PAYMENTS: Spring Boot, Kotlin, WebFlux y PostgreSQL. La app de escritorio está en [stuvpayments-app](https://github.com/stuvvion-corp/stuvpayments-app). Qué se pidió y qué falta: [docs/REQUISITOS.md](docs/REQUISITOS.md).

## Módulos

| Módulo | Qué hace |
|---|---|
| `accounts` | Cuenta de Nuvei de cada cliente. Común |
| `ledger` | Contabilidad de doble partida. Común |
| `settlements` | Conciliación con el abono en el banco. Común |
| `access` | Horarios, personas de solo lectura y claves de API. Común |
| `audit` | Bitácora inalterable de cambios y descargas. Común |
| `signatures` | Firma del cliente en pantalla y su evidencia. Común |
| `ai` | Asistente con Amazon Bedrock, con el límite de tokens del plan de Manager. Común |
| `reminders` | Recordatorios de pago por correo. Común |
| `receipts` | Correo que confirma cada pago y devolución. Común |
| `claims` | Libro de reclamos. Común |
| `availability` | Disponibilidad del servicio por mes. Común |
| `points` | STUV QR: puntos de cobro con QR fijo por local o caja |
| `remittance` | STUV REMITTANCE: solo tecnología, con un operador simulado |
| `partners` | Socios y marca blanca |
| `disbursements` | STUV DISBURSE: órdenes de pago que se ejecutan en el banco de la organización |
| `collections` | STUV COLLECT: deudas, página de pago, avisos, reembolsos, pagos en caja, cierre diario y reportes |

## STUV COLLECT

Cobro de deudas con tarjeta. Cada cliente cobra con **su propia afiliación a Nuvei** (Paymentez) y recibe el dinero directamente en su banco. STUVVION no recibe ni guarda fondos, y aquí no entra ningún dato de tarjeta.

## Recorrido

1. El cliente registra su cuenta de Nuvei (`PUT /api/v1/nuvei-account`) y entrega a Nuvei el `callbackUrl` de la respuesta.
   LinkToPay lo contrata cada cliente directamente con Nuvei; aquí solo pone sus códigos.
2. Crea una deuda (`POST /api/v1/obligations`) y envía al pagador su `paymentUrl`.
3. El pagador abre la página y pulsa "Pagar". Solo entonces se pide un enlace a Nuvei, que dura una hora.
4. Nuvei envía un aviso firmado (`POST /webhooks/nuvei/{cuenta}`). Es lo único que confirma un pago; volver a la página no confirma nada.
5. El cliente sube el archivo de liquidación (`POST /api/v1/settlements`, `text/csv`) y ve qué cuadra y qué no.

## Cobros para otros productos de STUVVION

StuvCommerce conecta la pasarela del comercio y cobra a través de este servicio, con su cuenta de servicio de Management (scope `payments:charge`). Solo acepta esas cuentas: `GET|PUT /api/v1/service/organizations/{org}/integrations[/{provider}]` y `POST /api/v1/service/organizations/{org}/charges`, `GET .../charges/{reference}`, `POST .../cancel` y `.../refund`. Estos cobros no se facturan aquí (factura la tienda) y no exigen que el comercio use STUVVION PAYMENTS.

### Otras pasarelas
El propietario elige y configura la suya en **Integraciones** (`GET, PUT /api/v1/integrations/{pasarela}`): `nuvei`, `placetopay`, `paypal` o `stripe`, con sus propias credenciales, cifradas. Solo una cobra a la vez; las devoluciones van a la que cobró. Cada una muestra su dirección de avisos (`/webhooks/{pasarela}/{cuenta}`), que se registra en la pasarela. Lo que se ofrece sale del catálogo de Management (`pasarela-<nombre>`), que se administra en Manager; si Management no responde se ofrecen todas.

PayPal, PlacetoPay y Stripe están escritas según su documentación y probadas contra un servidor simulado, **no contra sus ambientes de prueba**. Añadir otra pasarela es escribir un `PaymentGateway`, su `GatewayType` y registrarlo en `WiringConfig`.

## STUV PAY y STUV QR

- **Tienda en línea.** `POST /api/v1/obligations` admite `returnUrl` (`https`): la página de pago muestra "Volver a …". Volver no confirma el pago; lo confirma el aviso al sistema de la organización. Para WooCommerce hay un [plugin](plugins/woocommerce/README.md).
- **QR dinámico.** El `paymentUrl` de cualquier cobro puede mostrarse como QR.
- **QR fijo.** Cada punto de cobro (local, caja) tiene una dirección `/q/…`. Quien la abre escribe sus datos (y el valor, si el punto no lo fija) y pasa a la página de pago. La referencia empieza con el código del punto. Los cobros de QR sin pagar se anulan a las 24 horas; hay un tope de 120 por hora y punto.
- Estos QR abren la página de pago de la organización. **No son un QR interbancario**: eso exige convenios que no existen.

## STUV REMITTANCE (solo tecnología)

Cotización, beneficiarios (documento y cuenta cifrados), envío y recepción, estados y trazabilidad, detrás de la interfaz `RemittanceProvider`. **STUVVION no recibe, guarda ni mueve dinero** y no existe ningún acuerdo con un operador. Con `REMITTANCE_PROVIDER=simulator` funciona una simulación sin tarifas ni tasas; vacío (por defecto) está apagado y así debe quedar en producción.

Antes de conectar un operador real faltan: su contrato, confirmar con un abogado qué autorización se necesita, los controles de prevención de lavado de activos que exija, y la eliminación de datos de beneficiarios a pedido.

## Socios y marca blanca

Niveles: plataforma → socio → comercio → local y caja (los dos últimos, en los puntos de QR). Quien opera la plataforma decide qué organizaciones son socias con `PARTNER_ORG_IDS`. El socio guarda su nombre, color, contacto y logotipo (PNG de hasta 100 KB) y genera un código de un solo uso, válido 7 días; el propietario de un comercio lo escribe para unirse y puede salir cuando quiera. Desde entonces sus páginas de pago, reclamos y QR llevan la marca del socio. El socio ve totales por comercio (pagado en 30 días y pendiente), nunca cobros ni datos de quienes pagan. El socio puede anotar la comisión acordada con cada comercio y ver el cálculo por mes; aquí no se cobra ni se descuenta.

## STUV DISBURSE

Órdenes de pago a proveedores o personal: se suben en CSV (`nombre,documento,banco,tipo,cuenta,valor,concepto`; admite `;`), el propietario las aprueba, descarga el archivo, paga en su banco y anota el comprobante o los rechazos. Volver a descargar la misma orden pide confirmarlo. Quien la prepara no puede aprobarla, salvo que el propietario lo permita (organizaciones de una sola persona). **STUVVION no mueve dinero** ni se conecta a ningún banco, y el archivo descargado no sigue el formato de un banco en particular.

## STUV CONNECT

Otro sistema se conecta por la API y los avisos firmados (ver [Conectar otro sistema](#conectar-otro-sistema)) o sube un CSV de cobros a `POST /api/v1/obligations/import` (`referencia,nombre,correo,concepto,valor,iva`, opcionales `vence`, `identificacion`, `tipo_id`, `nombre_factura` y `direccion`; hasta 500 líneas). Conectores con bancos u otros proveedores necesitan su documentación y su acuerdo.

## API

JWT de Management, o una clave en `X-Api-Key` (ver [Conectar otro sistema](#conectar-otro-sistema)). Los operadores (`MEMBER`) consultan, crean cobros, toman firmas y, si el propietario los autoriza, registran pagos en caja. Anular, reembolsar, conciliar, resolver diferencias, los horarios y la cuenta de Nuvei: solo `OWNER`. Importes en centavos de USD.

| Ruta | Uso |
|---|---|
| `GET, PUT /api/v1/nuvei-account` | Cuenta de Nuvei. La clave no se devuelve nunca |
| `POST /api/v1/obligations` | Crear deuda. Exige `Idempotency-Key`; misma clave con otros datos: 409 |
| `GET /api/v1/obligations` | Lista. Filtros `status`, `before`, `limit`; `reference` busca una |
| `GET /api/v1/obligations/{id}` | Detalle con sus pagos |
| `PUT /api/v1/obligations/{id}/payer` | Corregir el nombre o el correo de a quién se cobra (propietario) |
| `POST /api/v1/obligations/{id}/cancel` | Anular una deuda pendiente |
| `POST /api/v1/obligations/{id}/payments` | Registrar un pago en efectivo, por transferencia u otro medio |
| `POST /api/v1/payments/{id}/refund` | Devolver un pago completo. No hay devolución parcial: Nuvei la rechaza con la adquirente de Ecuador (probado en su ambiente de pruebas el 24/12/2026) |
| `GET, PUT /api/v1/collection-calendar` | Hora de corte, fines de semana y feriados |
| `GET /api/v1/reports/daily`, `daily.csv`, `payments.csv`, `audit.csv` | Reportes entre `from` y `to`, hasta 366 días |
| `GET /api/v1/audit` | Bitácora. Propietario y personas de solo lectura |
| `GET /api/v1/access/read-only`, `PUT …/read-only/{userId}` | Personas que solo consultan |
| `GET /api/v1/access/cashiers`, `PUT …/cashiers/{userId}` | Operadores que pueden registrar pagos en caja |
| `GET, POST, DELETE /api/v1/api-keys` | Claves para otros sistemas |
| `GET, PUT, DELETE /api/v1/webhook`, `POST …/test`, `GET …/deliveries`, `POST …/deliveries/{id}/retry` | Avisos al sistema de la organización |
| `GET, PUT /api/v1/invoicing-settings`, `GET …/emission-points` | Encender la factura electrónica y elegir el punto de emisión |
| `GET /api/v1/obligations/{id}/invoice`, `invoice.pdf`, `POST …/invoice/credit-note` | Factura de un cobro |
| `PUT /api/v1/obligations/{id}/buyer` | A nombre de quién va la factura. Reintenta una rechazada |
| `GET /api/v1/invoices/attention` | Facturas que necesitan que alguien haga algo |
| `POST /api/v1/personal-data/preview`, `…/erasures` | Eliminar los datos de una persona |
| `GET /api/v1/summary` | Totales de la pantalla de inicio, calculados en la base |
| `GET, POST /api/v1/obligations/{id}/signatures`, `GET …/signatures/statement` | Firmas del cliente y el texto que acepta |
| `GET /api/v1/access/me` | Si la persona puede entrar ahora |
| `GET, PUT, DELETE /api/v1/access/schedules` | Horarios de los operadores |
| `GET, PUT /api/v1/reminder-rule` | Recordatorios automáticos: días, asunto y mensaje |
| `GET, POST /api/v1/obligations/{id}/reminders` | Recordatorios de un cobro; enviar uno revisado |
| `GET /api/v1/ai/tokens` | Límite de tokens de IA del plan y lo usado este mes |
| `POST /api/v1/ai/questions` | Pregunta en español sobre los cobros |
| `POST /api/v1/ai/obligations/{id}/reminder` | Borrador de recordatorio |
| `POST /api/v1/ai/incidents/{id}/explanation` | Explica una diferencia |
| `GET /api/v1/payments/unsettled` | Pagos aprobados que Nuvei aún no ha abonado |
| `POST /api/v1/settlements` | Importar una liquidación |
| `GET /api/v1/incidents`, `POST /api/v1/incidents/{id}/resolve` | Diferencias que revisa una persona |
| `GET /api/v1/ledger/balances` | Totales por cuenta contable |
| `GET, POST /api/v1/collection-points`, `PUT …/{id}` | Puntos de cobro con QR fijo |
| `GET /api/v1/remittances/status`, `…/beneficiaries`, `POST …/quotes`, `GET, POST /api/v1/remittances`, `POST …/{id}/refresh`, `…/cancel` | Remesas (propietario) |
| `GET /api/v1/partner`, `PUT …/brand`, `PUT, DELETE …/logo`, `POST …/invites`, `GET …/merchants`, `DELETE …/merchants/{id}` | Socio (propietario) |
| `POST, DELETE /api/v1/partner-link` | Unirse a un socio o salir (propietario del comercio) |
| `POST /api/v1/obligations/import` | Carga masiva de cobros desde CSV |
| `GET, POST /api/v1/disbursements`, `GET …/{id}`, `POST …/approve`, `…/export`, `…/paid`, `…/items/{line}/reject`, `…/cancel` | Órdenes de pago |

Fuera de su horario, un operador recibe 403 con el código `outside_schedule`.

El archivo de liquidación usa un [formato propio](docs/FORMATO_LIQUIDACION.md). El mismo archivo no se importa dos veces: para reintentar líneas desconocidas, súbelas en un archivo nuevo.

## Conectar otro sistema

El propietario crea una clave (`POST /api/v1/api-keys`); se muestra una sola vez y se puede revocar. Va en la cabecera `X-Api-Key` y solo sirve para crear y consultar deudas con su factura, ver el resumen y descargar los reportes de cobros. Para registrar pagos hay que permitirlo al crearla (`canRecordPayments`). No sirve para anular, reembolsar ni cambiar la configuración. No le aplica el horario de las personas.

```
curl -H "X-Api-Key: $CLAVE" "https://pay.stuvvion.com/api/v1/obligations?reference=PREDIO-1"
```

### Avisos

El propietario indica una dirección https (`PUT /api/v1/webhook`) y recibe un secreto, una sola vez. Al pagarse o devolverse un cobro se envía:

```
POST <dirección>
Stuvpayments-Event-Id: <id>
Stuvpayments-Signature: t=<segundos>,v1=<hex de HMAC-SHA256(secreto, "<t>.<cuerpo>")>

{"id":"…","type":"charge.paid","createdAt":"…","data":{"obligationId":"…","reference":"PREDIO-1","paymentId":"…","amountCents":500,"channel":"CARD"}}
```

`type` es `charge.paid`, `charge.refunded` o `test`. No lleva nombres ni correos. Quien lo recibe debe comprobar la firma, rechazar un `t` antiguo, responder 2xx en menos de 10 segundos e ignorar un `id` repetido. Si falla, se repite hasta nueve veces en unos tres días; después se puede reenviar a mano. No se siguen redirecciones ni se envía a direcciones internas.

## Factura electrónica

Con `INVOICING_URL` y la cuenta de servicio de Management configuradas, cada organización puede encenderla. Desde entonces, cada pago confirmado (tarjeta o caja) genera su factura en STUVVION Facturación, con el emisor y el certificado de esa organización. Necesita tener Facturación contratada.

- **No se duplica ni frena el cobro.** Se anota en la misma transacción que el pago y se envía después. La solicitud se guarda antes de enviarla y se repite idéntica, con la misma clave, hasta tener respuesta.
- **A nombre de quién.** Los datos de `buyer`, o consumidor final. Desde US$ 50 exige identificación ([Decreto 586](https://nmslaw.com.ec/blog/2022/11/20/facturas-identificacion-adquiriente/)): sin ella queda en espera (`NEEDS_DATA`).
- **IVA.** El porcentaje del cobro. Con 0 % se factura como tarifa 0; no distingue «exento» ni «no objeto». Algunos totales no son base más IVA con dos decimales (80,00 al 15 %): la factura sale un centavo menor, como en Management.
- **Forma de pago.** Tarjeta: 19 (Nuvei no avisa si es de débito). Efectivo: 01. Transferencia y otros: 20.
- **Devoluciones.** Si aún no se envió, se cancela. Si ya se autorizó, se emite sola la nota de crédito por el total, con la misma protección contra duplicados y aunque la facturación se haya apagado después. Si el SRI la rechaza, el propietario puede volver a emitirla o anotar cómo se resolvió.
- **Consumidor final.** Desde el 1 de enero de 2026 esas facturas [no se anulan ni admiten nota de crédito](https://nmslaw.com.ec/blog/2026/01/04/anulacion-comprobantes-electronicos-2026-ecuador/): si se devuelve el pago, quedan marcadas (`NOT_ALLOWED`) para que lo resuelva el contador. **Debe confirmarlo un contador.**

Las facturas a consumidor final no admiten nota de crédito. Para evitarlas, el propietario puede exigir la identificación del cliente en cada cobro nuevo (`PUT /api/v1/charge-settings`); viene apagado y también se aplica a las claves de API. No cambia los cobros ya creados.

## Reclamos

Desde la página de pago (`/p/{token}/reclamo`) quien paga presenta un reclamo sin cuenta, recibe un número y ve ahí la respuesta; quien tenga el enlace ve las respuestas, pero no el nombre ni el contacto. La organización también registra los que llegan por otra vía (`POST /api/v1/obligations/{id}/claims`), los responde (`POST /api/v1/claims/{id}/answer`), los mide (`GET /api/v1/claims/summary`) y los descarga (`GET /api/v1/reports/claims.csv`). Si la persona dejó un correo, la respuesta también se le envía.

Guarda lo que pide el [artículo 5 del Reglamento a la Ley de Defensa del Consumidor](https://quito.gob.ec/lotaip2013/a/REGLAMENTO_GENERAL_A_LA_LEY_DE_DEFENSA_DEL_CONSUMIDOR.pdf): motivo, fecha del problema y pedido. El plazo viene en 15 días calendario y cada organización lo cambia entre 1 y 30 (`PUT /api/v1/claim-settings`). Ese es el máximo del artículo 33 para servicios públicos domiciliarios; no encontramos uno general. **Debe confirmarlo un abogado**, y los plazos de cada contrato prevalecen.

## Datos personales

El propietario indica la dirección de su aviso de privacidad (`PUT /api/v1/privacy-notice`), y la página de pago y la de reclamos la enlazan. El texto es responsabilidad de cada organización.

El propietario busca a una persona por correo o identificación (de la factura o de una firma) y ve qué pasará antes de confirmarlo. No se puede deshacer.

- **Cobros anulados y sin pagos:** se eliminan nombre, correo, identificación, referencia, concepto y firma. Quedan el importe, las fechas y la huella de la firma.
- **Cobros con algún pago:** se elimina el correo y el resto se conserva siete años desde el último movimiento; luego se elimina solo. Es el plazo del [artículo 41 del Reglamento de Comprobantes de Venta](https://primicias.ec/noticias/economia/facturacion-electronica-sri-comprobantes-iva), y el artículo 18 de la [ley de datos personales](https://faolex.fao.org/docs/pdf/ecu213345.pdf) exceptúa lo que exige otra ley. **Debe confirmarlo un abogado.**
- **Cobros pendientes o con un reclamo sin responder:** no se tocan. Antes hay que cobrarlos o anularlos, y responder el reclamo.
- La ley da 15 días para responder. No alcanza a Nuvei, a Facturación, a los correos ya enviados ni a las copias de seguridad.

## Reembolsos

Se devuelve el pago completo; Nuvei no documenta la devolución parcial para Ecuador. Si Nuvei confirma al momento, queda devuelto. Si responde que está pendiente, o no responde, sigue aprobado hasta que llegue su aviso, y no se puede volver a pedir hasta pasados 10 minutos. Un pago en caja solo se anota como devuelto: el dinero lo entrega el cliente.

## Cierre diario y bitácora

- Cada pago guarda su **día contable** al registrarse. Lo cobrado desde la hora de corte pasa al día siguiente, saltando feriados y fines de semana si así se configura. Cambiar el calendario no mueve lo ya registrado. Una devolución cuenta en el día en que se hace.
- La **bitácora** guarda usuario, hora, IP, operación y resultado de cada cambio y descarga, también de los rechazados, y nunca el contenido enviado. PostgreSQL rechaza modificarla o borrarla; quien administre la base podría quitar esa protección.

## Alertas y disponibilidad

Cada cinco minutos se repasa la bitácora del día y se avisa cuando una misma persona llega a 5 devoluciones, 10 anulaciones, 10 intentos sin permiso, 20 descargas, 4 direcciones IP o 5 eliminaciones de datos personales (`AlertKind`; una clave de API, 200 descargas). Son límites iniciales elegidos por nosotros, no una norma. Solo avisa: no bloquea a nadie. Se ven en `GET /api/v1/alerts`, se cierran con una nota (`POST /api/v1/alerts/{id}/review`) y se abren de nuevo si la cuenta llega al doble. El propietario puede recibirlas por correo (`PUT /api/v1/alert-settings`).

La disponibilidad se mide con un latido cada 15 segundos que también comprueba la base (`GET /api/v1/availability`, por mes, con cada interrupción). Una pausa de hasta 45 segundos no cuenta. Las paradas para actualizar sí cuentan. Como mide desde dentro, **no ve los fallos del dominio, de Nginx ni de la red**: para un compromiso contractual hace falta además un monitor externo que consulte `/actuator/health`.

## Inteligencia artificial

- **Los planes son de Manager.** El límite mensual de tokens (`ai.tokens.monthly`) sale del plan de `stuvpayments` que tenga la organización, y ahí se cobra. Solo cuentan las suscripciones activas o de prueba.
- **Sin límite disponible no hay IA.** Cada consulta aparta antes el máximo que puede gastar y al terminar anota lo que gastó. Si no alcanza, responde 402 (`insufficient_tokens`). Si la consulta falla, no cuenta. El mes es el calendario en UTC.
- **El consumo se reporta** a Management cada minuto (métrica `ai.tokens`), sin duplicarlo al reintentar. Necesita la migración V38 de Management.
- **Solo lee y propone.** No puede mover dinero, anular cobros ni enviar mensajes.
- **Datos mínimos.** El modelo no recibe el nombre, el correo ni el enlace de quien paga (salvo lo que alguien escriba en una pregunta o en el concepto), y no se guardan los textos.
- **Las cifras no las escribe la IA.** Convierte la pregunta en un filtro; la base busca y suma, y la app muestra qué se buscó.

## Recordatorios

Salen entre las 9:00 y las 19:00 de Ecuador, uno por cobro y día configurado, solo si el cobro sigue pendiente y la cuenta de Nuvei está activa. Un correo fallido se reintenta hasta tres veces con la misma clave de idempotencia. Los que envía una persona se limitan a tres cada 24 horas por cobro. Usan la API de Resend (`RESEND_API_KEY`, `MAIL_FROM`), como Facturación.

## Confirmación de pago

Nuvei exige avisar por correo al cliente de cada pago, con el detalle, la transacción y la autorización. `receipts` anota ese correo en la misma transacción que el pago y lo envía después, con cinco reintentos. Los que no salen aparecen en `GET /api/v1/receipts/failed` y se pueden reenviar (`POST /api/v1/receipts/{id}/retry`). También avisa de las devoluciones y de los pagos en caja. Sin correo configurado (`RESEND_API_KEY`) no se envía ninguno, así que **hace falta para pasar a producción con Nuvei**.

## Garantías, y qué las sostiene

- **Un aviso repetido no paga dos veces.** Transacción única por organización en la base.
- **Un solo enlace vivo por deuda.** Tras caducar se esperan 10 minutos antes de pedir otro. Si aun así llega un segundo pago, queda aparte (`excess`) y en la bandeja para devolverlo.
- **El importe debe coincidir** con la deuda; si no, no se da por pagada.
- **La contabilidad cuadra y no se edita.** Lo exige PostgreSQL con disparadores, no solo el código.
- **Las claves de Nuvei se guardan cifradas** (AES-256-GCM) con `CREDENTIALS_KEY`, que no está en la base.

## Límites conocidos

- Contra Nuvei solo se ha probado en su ambiente de pruebas (23/12/2026), con peticiones iguales a las de este código: crear el enlace, pagarlo y devolverlo. Falta recibir su aviso de pago en el sistema desplegado, y todo en producción.
- La cuenta de Nuvei debe firmar los avisos con HMAC-SHA256. La firma antigua (MD5) no se acepta.
- El IVA se envía por deuda (hoy, 15 % según el SRI). El ambiente de pruebas de Nuvei aceptó el 15, aunque su documentación todavía menciona 0 o 12.
- Si Nuvei agota los reintentos de un aviso (48 h), el pago no aparece solo: Nuvei no permite buscar por nuestra referencia. Se detecta en la liquidación como `UNKNOWN_PAYMENT`.
- Los reembolsos usan otro servidor de Nuvei (`ccapi`), que en pruebas acepta las mismas credenciales de LinkToPay. Los parciales se hacen en su panel y llegan como diferencia.

## Desarrollo

```
./gradlew test              # unitarias y arquitectura
./gradlew integrationTest   # requiere Docker (PostgreSQL 17)
```

Los contextos (cada módulo de la tabla) solo se hablan por sus paquetes `api`; `ArchitectureTest` lo comprueba. Las variables de entorno están en `.env.example`.

## Avisos a quien opera la plataforma

Con `OPERATIONS_EMAIL` (y el correo de Resend configurado) llega un resumen de los errores internos, como mucho cada 15 minutos. No lleva datos de clientes. Complementa al monitor externo, que solo ve si el servicio responde.

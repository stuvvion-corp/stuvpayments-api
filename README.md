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
| `ai` | Asistente con Amazon Bedrock y tokens prepagados. Común |
| `reminders` | Recordatorios de pago por correo. Común |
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

## API

JWT de Management, o una clave en `X-Api-Key` (ver [Conectar otro sistema](#conectar-otro-sistema)). Los operadores (`MEMBER`) consultan, crean cobros, registran pagos en caja y toman firmas. Anular, reembolsar, conciliar, resolver diferencias, los horarios y la cuenta de Nuvei: solo `OWNER`. Importes en centavos de USD.

| Ruta | Uso |
|---|---|
| `GET, PUT /api/v1/nuvei-account` | Cuenta de Nuvei. La clave no se devuelve nunca |
| `POST /api/v1/obligations` | Crear deuda. Exige `Idempotency-Key`; misma clave con otros datos: 409 |
| `GET /api/v1/obligations` | Lista. Filtros `status`, `before`, `limit`; `reference` busca una |
| `GET /api/v1/obligations/{id}` | Detalle con sus pagos |
| `POST /api/v1/obligations/{id}/cancel` | Anular una deuda pendiente |
| `POST /api/v1/obligations/{id}/payments` | Registrar un pago en efectivo, por transferencia u otro medio |
| `POST /api/v1/payments/{id}/refund` | Devolver un pago completo |
| `GET, PUT /api/v1/collection-calendar` | Hora de corte, fines de semana y feriados |
| `GET /api/v1/reports/daily`, `daily.csv`, `payments.csv`, `audit.csv` | Reportes entre `from` y `to`, hasta 366 días |
| `GET /api/v1/audit` | Bitácora. Propietario y personas de solo lectura |
| `GET /api/v1/access/read-only`, `PUT …/read-only/{userId}` | Personas que solo consultan |
| `GET, POST, DELETE /api/v1/api-keys` | Claves para otros sistemas |
| `GET /api/v1/summary` | Totales de la pantalla de inicio, calculados en la base |
| `GET, POST /api/v1/obligations/{id}/signatures`, `GET …/signatures/statement` | Firmas del cliente y el texto que acepta |
| `GET /api/v1/access/me` | Si la persona puede entrar ahora |
| `GET, PUT, DELETE /api/v1/access/schedules` | Horarios de los operadores |
| `GET, PUT /api/v1/reminder-rule` | Recordatorios automáticos: días, asunto y mensaje |
| `GET, POST /api/v1/obligations/{id}/reminders` | Recordatorios de un cobro; enviar uno revisado |
| `GET /api/v1/ai/tokens`, `POST /api/v1/ai/tokens/purchases` | Saldo y compra de tokens de IA |
| `POST /api/v1/ai/questions` | Pregunta en español sobre los cobros |
| `POST /api/v1/ai/obligations/{id}/reminder` | Borrador de recordatorio |
| `POST /api/v1/ai/incidents/{id}/explanation` | Explica una diferencia |
| `GET /api/v1/payments/unsettled` | Pagos aprobados que Nuvei aún no ha abonado |
| `POST /api/v1/settlements` | Importar una liquidación |
| `GET /api/v1/incidents`, `POST /api/v1/incidents/{id}/resolve` | Diferencias que revisa una persona |
| `GET /api/v1/ledger/balances` | Totales por cuenta contable |

Fuera de su horario, un operador recibe 403 con el código `outside_schedule`.

El archivo de liquidación usa un [formato propio](docs/FORMATO_LIQUIDACION.md). El mismo archivo no se importa dos veces: para reintentar líneas desconocidas, súbelas en un archivo nuevo.

## Conectar otro sistema

El propietario crea una clave (`POST /api/v1/api-keys`); se muestra una sola vez y se puede revocar. Va en la cabecera `X-Api-Key` y solo sirve para crear y consultar deudas, registrar pagos, ver el resumen y descargar los reportes de cobros. No sirve para anular, reembolsar ni cambiar la configuración. No le aplica el horario de las personas.

```
curl -H "X-Api-Key: $CLAVE" "https://pay.stuvvion.com/api/v1/obligations?reference=PREDIO-1"
```

Todavía no avisamos al otro sistema cuando se paga: tiene que consultarlo.

## Reembolsos

Se devuelve el pago completo; Nuvei no documenta la devolución parcial para Ecuador. Si Nuvei confirma al momento, queda devuelto. Si responde que está pendiente, o no responde, sigue aprobado hasta que llegue su aviso, y no se puede volver a pedir hasta pasados 10 minutos. Un pago en caja solo se anota como devuelto: el dinero lo entrega el cliente.

## Cierre diario y bitácora

- Cada pago guarda su **día contable** al registrarse. Lo cobrado desde la hora de corte pasa al día siguiente, saltando feriados y fines de semana si así se configura. Cambiar el calendario no mueve lo ya registrado. Una devolución cuenta en el día en que se hace.
- La **bitácora** guarda usuario, hora, IP, operación y resultado de cada cambio y descarga, también de los rechazados, y nunca el contenido enviado. PostgreSQL rechaza modificarla o borrarla; quien administre la base podría quitar esa protección.

## Inteligencia artificial

- **Prepago.** La organización compra un paquete de tokens a STUVVION. La compra es un cobro más, de la organización indicada en `AI_SELLER_ORG_ID`, y los tokens se activan solos cuando Nuvei confirma el pago.
- **Sin saldo no hay IA.** Cada consulta aparta antes el máximo que puede gastar y al terminar cobra lo que gastó. Si no alcanza, responde 402 (`insufficient_tokens`). Si la consulta falla, no cobra.
- **Solo lee y propone.** No puede mover dinero, anular cobros ni enviar mensajes.
- **Datos mínimos.** El modelo no recibe el nombre, el correo ni el enlace de quien paga (salvo lo que alguien escriba en una pregunta o en el concepto), y no se guardan los textos.
- **Las cifras no las escribe la IA.** Convierte la pregunta en un filtro; la base busca y suma, y la app muestra qué se buscó.
- **Precios:** `AI_PACKAGES=tokens:centavos,…` con IVA incluido. Vacío: no se venden. Si la cuenta de Nuvei vendedora está en pruebas, los pagos de prueba también activan tokens.

## Recordatorios

Salen entre las 9:00 y las 19:00 de Ecuador, uno por cobro y día configurado, solo si el cobro sigue pendiente y la cuenta de Nuvei está activa. Un correo fallido se reintenta hasta tres veces con la misma clave de idempotencia. Los que envía una persona se limitan a tres cada 24 horas por cobro. Usan la API de Resend (`RESEND_API_KEY`, `MAIL_FROM`), como Facturación.

## Garantías, y qué las sostiene

- **Un aviso repetido no paga dos veces.** Transacción única por organización en la base.
- **Un solo enlace vivo por deuda.** Tras caducar se esperan 10 minutos antes de pedir otro. Si aun así llega un segundo pago, queda aparte (`excess`) y en la bandeja para devolverlo.
- **El importe debe coincidir** con la deuda; si no, no se da por pagada.
- **La contabilidad cuadra y no se edita.** Lo exige PostgreSQL con disparadores, no solo el código.
- **Las claves de Nuvei se guardan cifradas** (AES-256-GCM) con `CREDENTIALS_KEY`, que no está en la base.

## Límites conocidos

- Nunca se ha ejecutado contra Nuvei: las pruebas usan un servidor local que imita su documentación.
- La cuenta de Nuvei debe firmar los avisos con HMAC-SHA256. La firma antigua (MD5) no se acepta.
- El IVA se envía por deuda (hoy, 15 % según el SRI). La documentación de Nuvei todavía menciona 0 o 12: hay que comprobar el 15 en su ambiente de pruebas.
- Si Nuvei agota los reintentos de un aviso (48 h), el pago no aparece solo: Nuvei no permite buscar por nuestra referencia. Se detecta en la liquidación como `UNKNOWN_PAYMENT`.
- Los reembolsos usan otro servidor de Nuvei (`ccapi`). Falta comprobar con ellos que acepta las mismas credenciales de LinkToPay. Los parciales se hacen en su panel y llegan como diferencia.

## Desarrollo

```
./gradlew test              # unitarias y arquitectura
./gradlew integrationTest   # requiere Docker (PostgreSQL 17)
```

Los contextos (cada módulo de la tabla) solo se hablan por sus paquetes `api`; `ArchitectureTest` lo comprueba. Las variables de entorno están en `.env.example`.

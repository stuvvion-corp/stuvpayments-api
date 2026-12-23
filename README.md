# stuvcollect

STUV COLLECT: cobro de deudas con tarjeta. Cada cliente cobra con **su propia afiliación a Nuvei** (Paymentez) y recibe el dinero directamente en su banco. STUVVION no recibe ni guarda fondos, y aquí no entra ningún dato de tarjeta.

## Recorrido

1. El cliente registra su cuenta de Nuvei (`PUT /api/v1/nuvei-account`) y entrega a Nuvei el `callbackUrl` de la respuesta.
2. Crea una deuda (`POST /api/v1/obligations`) y envía al pagador su `paymentUrl`.
3. El pagador abre la página y pulsa "Pagar". Solo entonces se pide un enlace a Nuvei, que dura una hora.
4. Nuvei envía un aviso firmado (`POST /webhooks/nuvei/{cuenta}`). Es lo único que confirma un pago; volver a la página no confirma nada.
5. El cliente sube el archivo de liquidación (`POST /api/v1/settlements`, `text/csv`) y ve qué cuadra y qué no.

## API

JWT de Management. Consultar: cualquier miembro. Escribir, y ver la cuenta de Nuvei: solo `OWNER`. Importes en centavos de USD.

| Ruta | Uso |
|---|---|
| `GET, PUT /api/v1/nuvei-account` | Cuenta de Nuvei. La clave no se devuelve nunca |
| `POST /api/v1/obligations` | Crear deuda. Exige `Idempotency-Key`; misma clave con otros datos: 409 |
| `GET /api/v1/obligations` | Lista. Filtros `status`, `before`, `limit` |
| `GET /api/v1/obligations/{id}` | Detalle con sus pagos |
| `POST /api/v1/obligations/{id}/cancel` | Anular una deuda pendiente |
| `GET /api/v1/payments/unsettled` | Pagos aprobados que Nuvei aún no ha abonado |
| `POST /api/v1/settlements` | Importar una liquidación |
| `GET /api/v1/incidents`, `POST /api/v1/incidents/{id}/resolve` | Diferencias que revisa una persona |
| `GET /api/v1/ledger/balances` | Totales por cuenta contable |

El archivo de liquidación es `transaccion,bruto,neto,fecha` (fecha `AAAA-MM-DD`; también con `;` y coma decimal). Nuvei no documenta un formato propio, así que su archivo se adapta a este. El mismo archivo no se importa dos veces: para reintentar líneas desconocidas, súbelas en un archivo nuevo.

## Garantías, y qué las sostiene

- **Un aviso repetido no paga dos veces.** Transacción única por organización en la base.
- **Un solo enlace vivo por deuda.** Tras caducar se esperan 10 minutos antes de pedir otro. Si aun así llega un segundo pago, queda aparte (`excess`) y en la bandeja para devolverlo.
- **El importe debe coincidir** con la deuda; si no, no se da por pagada.
- **La contabilidad cuadra y no se edita.** Lo exige PostgreSQL con disparadores, no solo el código.
- **Las claves de Nuvei se guardan cifradas** (AES-256-GCM) con `CREDENTIALS_KEY`, que no está en la base.

## Límites conocidos

- Nunca se ha ejecutado contra Nuvei: las pruebas usan un servidor local que imita su documentación.
- La cuenta de Nuvei debe firmar los avisos con HMAC-SHA256. La firma antigua (MD5) no se acepta.
- La documentación de Nuvei indica IVA de 0 o 12 para Ecuador. Falta confirmar 15.
- Si Nuvei agota los reintentos de un aviso (48 h), el pago no aparece solo: Nuvei no permite buscar por nuestra referencia. Se detecta en la liquidación como `UNKNOWN_PAYMENT`.
- Los reembolsos se hacen en el panel de Nuvei; aquí se registran con el aviso.

## Desarrollo

```
./gradlew test              # unitarias y arquitectura
./gradlew integrationTest   # requiere Docker (PostgreSQL 17)
```

Los contextos (`accounts`, `collections`, `ledger`, `settlements`) solo se hablan por sus paquetes `api`; `ArchitectureTest` lo comprueba. Las variables de entorno están en `.env.example`.

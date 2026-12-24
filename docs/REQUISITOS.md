# Requisitos y estado

Actualizado el 24 de diciembre de 2026.

| Requisito | Estado |
|---|---|
| Backend y frontend en repositorios separados | Hecho: `stuvpayments-api` y `stuvpayments-app` |
| Frontend en Kotlin Multiplatform | Hecho para escritorio. Android, iOS y web: pendientes |
| Instalable en macOS y Windows | Configurado. Falta crear y probar cada instalador en su sistema, y firmarlos |
| Compatible con las impresoras | Hecho con el diálogo del sistema. Falta probar con impresoras reales |
| Horarios de acceso | Hecho. Por organización o por operador; lo exige el backend |
| Firma del cliente en pantalla | Hecho |
| Entrar con huella | Hecho con Touch ID y Windows Hello, opcional. Falta probarlo en un Mac y un Windows reales |
| Backend Spring Boot, Kotlin, WebFlux | Hecho |
| Inteligencia artificial | Hecho: tokens según el plan de Manager, preguntas sobre cobros, recordatorios y explicación de diferencias. Falta probarla con el modelo real |
| Correo que confirma cada pago y devolución | Hecho, con la transacción y la autorización, como exige Nuvei. Falta probar con el correo real |
| Recordatorios automáticos por correo | Hecho. Falta probar con el correo real |
| Cobro real con Nuvei | El 23/12/2026 se creó un enlace, se pagó con tarjeta de prueba y se devolvió en el ambiente de pruebas de Nuvei, con peticiones iguales a las de este código. Falta hacerlo con el sistema desplegado, incluido el aviso de pago, y en producción |
| Reembolsos | Hecho, solo del total. La devolución parcial la rechaza Nuvei (`The partial refund is not supported by carrier`, probado el 24/12/2026 con la adquirente DataFast). Las credenciales de LinkToPay sirven para devolver, comprobado en el ambiente de pruebas de Nuvei |
| Pagos en caja (efectivo, transferencia) | Hecho. Solo los registra quien el propietario autoriza |
| Bitácora con usuario, hora e IP, y personas de solo lectura | Hecho |
| Cierre diario con hora de corte, y reportes descargables | Hecho |
| API para que una entidad consulte deudas y registre pagos | Hecho, con aviso firmado cuando se paga o se devuelve |
| Factura electrónica de cada pago | Hecho, por STUVVION Facturación. Falta probarla con el sistema real y el ambiente de pruebas del SRI. La nota de crédito de una devolución también sale sola, salvo en facturas a consumidor final, donde el SRI no la admite |
| Registro de reclamos con plazo de respuesta | Hecho: quien paga reclama desde su enlace de pago y la organización también los registra. Falta confirmar el plazo legal (viene en 15 días) |
| Alertas de comportamiento anormal | Hecho: seis reglas sobre la bitácora, con aviso por correo. Falta ajustar los límites con uso real |
| Medir la disponibilidad | Hecho, desde dentro del servicio. Falta contratar un monitor externo si el contrato exige medirla desde fuera |
| Eliminar datos personales a pedido | Hecho, conservando siete años lo que respalda un pago. Falta que un abogado confirme el criterio |
| Corregir el nombre y el correo de un cobro | Hecho |
| STUV PAY: pasarela para tiendas en línea | Hecho: API, enlace de pago, aviso firmado y regreso a la tienda. Solo tarjeta, por la cuenta de Nuvei de cada cliente |
| STUV QR: fijo y dinámico | Hecho como QR que abre la página de pago. No es un QR interbancario |
| STUV COLLECT | Hecho |
| STUV SETTLEMENT | Hecha la conciliación con el abono de Nuvei |
| STUV REMITTANCE | Solo tecnología, con operador simulado y apagado. Sin acuerdos no puede operar |
| STUV DISBURSE | Órdenes de pago que la organización ejecuta en su banco. No mueve dinero ni se conecta a bancos |
| STUV CONNECT | API, avisos firmados y carga masiva por CSV. Faltan conectores con bancos u otros proveedores, que necesitan su documentación y acuerdo |
| Plataforma, socio, comercio, local y caja; marca blanca | Hecho en las páginas de pago y en la aplicación (color, nombre y logotipo del socio). La comisión del socio se calcula por mes; no se cobra ni se descuenta |

## Decisiones

**REST, no GraphQL.** Lo que hace pesada una consulta es el SQL y el tamaño de la respuesta, no el protocolo. Cada pantalla tiene su respuesta: las listas van por páginas y los totales los calcula la base (`/api/v1/summary`). GraphQL se puede añadir después si aparecen tableros con combinaciones de datos imprevisibles.

**La firma en pantalla es evidencia de aceptación.** Se guardan el trazo, el texto aceptado, la persona, la hora y una huella SHA-256, y no se puede modificar. No es la firma electrónica de los artículos 13 a 15 de la [Ley de Comercio Electrónico](https://www.arcotel.gob.ec/wp-content/uploads/2023/11/22_ley_de_comercio_electronico_firmas_y_mensajes_de_datos.pdf). Su valor legal debe confirmarlo un abogado.

**La huella es la del equipo** (Touch ID y [Windows Hello](https://learn.microsoft.com/en-us/windows/win32/api/userconsentverifierinterop/nf-userconsentverifierinterop-iuserconsentverifierinterop-requestverificationforwindowasync)). Nunca sale del equipo ni llega a STUVVION, y la contraseña sigue disponible. La norma ecuatoriana de datos biométricos exige consentimiento explícito, una alternativa equivalente y una evaluación de impacto ([resumen](https://www.ecija.com/actualidad-insights/nueva-norma-general-para-el-tratamiento-de-datos-biometricos/)).

**La IA propone y una persona decide.** Usa Amazon Bedrock con el rol del servidor, como StuvGraph. El límite mensual de tokens es parte del plan de cada organización en Manager, que es donde se cobra; al alcanzarlo se detiene. No mueve dinero, no anula cobros y no da pagos por confirmados.

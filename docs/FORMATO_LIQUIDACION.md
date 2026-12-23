# Formato de liquidación de STUVVION PAYMENTS

Nuvei no publica un formato de liquidación, así que este es el nuestro. Sirve para comprobar que cada pago aprobado llegó al banco del cliente, y cuánto se descontó.

Plantilla: [`plantilla-liquidacion.csv`](plantilla-liquidacion.csv). Se abre y se guarda con Excel ("CSV UTF-8 delimitado por comas"; en español Excel usa `;`).

| Columna | Qué es | Ejemplo |
|---|---|---|
| `transaccion` | Código de la transacción en Nuvei, el mismo que muestra su panel y nuestro detalle de pago (`providerTransaction`) | `CI-12345` |
| `bruto` | Lo que pagó la persona, en USD | `115,00` |
| `neto` | Lo que se abonó en el banco, ya descontadas comisiones y retenciones | `110,40` |
| `fecha` | Día del abono, `AAAA-MM-DD` | `2026-12-23` |

Reglas:

- La primera línea lleva esos cuatro nombres, en ese orden. Una línea por transacción, hasta 5.000.
- Separador `,` con decimales con punto, o separador `;` con decimales con coma o punto. Sin separador de miles.
- `neto` va de 0 a `bruto`. La diferencia se registra como descuentos, sin separar comisión de retención.
- Si una línea está mal escrita se rechaza todo el archivo y se indica cuál es.
- Excel puede cambiar la fecha a `23/12/2026` al guardar. Da formato de texto a esa columna.

| Resultado | Significado |
|---|---|
| `MATCHED` | Cuadra. El pago queda como abonado |
| `ALREADY_SETTLED` | Ese pago ya se había conciliado, o está repetido en el archivo |
| `AMOUNT_MISMATCH` | El bruto no es lo que se cobró. Va a la bandeja de diferencias |
| `PAYMENT_REVERSED` | El pago ya estaba devuelto. Va a la bandeja de diferencias |
| `UNKNOWN_PAYMENT` | No existe aquí: se cobró por otro medio, o se perdió su aviso |

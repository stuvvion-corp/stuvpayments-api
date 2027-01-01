<?php

$field = fn (string $name, string $title, string $type, array $more = []) => [
    'name' => $name, 'title' => $title, 'type' => $type, 'channel_based' => true, 'locale_based' => false,
] + $more;

return [
    [
        'key' => 'sales.payment_methods.stuvvion',
        'name' => 'STUVVION Payments',
        'info' => 'Crea la clave de API en la app, en Conexiones, y registra ahí como dirección de avisos: https://TU-TIENDA/stuvvion/webhook',
        'sort' => 10,
        'fields' => [
            $field('active', 'Activar', 'boolean'),
            $field('title', 'Nombre que ve el comprador', 'text', ['locale_based' => true]),
            $field('description', 'Descripción', 'textarea', ['locale_based' => true]),
            $field('api_url', 'Dirección de la API (vacía: https://payments.stuvvion.com)', 'text'),
            $field('api_key', 'Clave de API', 'password'),
            $field('secret', 'Secreto de los avisos', 'password'),
        ],
    ],
];

<?php

use Illuminate\Support\Facades\Route;
use Stuvvion\Bagisto\Http\PaymentController;

Route::group(['middleware' => ['web']], function () {
    Route::get('stuvvion/redirect', [PaymentController::class, 'redirect'])->name('stuvvion.redirect');
    Route::get('stuvvion/return', [PaymentController::class, 'back'])->name('stuvvion.return');
});

// Sin el grupo `web`: llega de un servidor, sin sesión ni token CSRF. La autentica su firma.
Route::post('stuvvion/webhook', [PaymentController::class, 'webhook'])->name('stuvvion.webhook');

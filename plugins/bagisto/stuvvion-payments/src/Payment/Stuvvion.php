<?php

namespace Stuvvion\Bagisto\Payment;

use Webkul\Payment\Payment\Payment;

class Stuvvion extends Payment
{
    protected $code = 'stuvvion';

    public function getRedirectUrl()
    {
        return route('stuvvion.redirect');
    }

    public function isAvailable()
    {
        $cart = $this->getCart();

        return parent::isAvailable() && $this->getConfigData('api_key') && $this->getConfigData('secret')
            && (! $cart || $cart->cart_currency_code === 'USD');
    }

    public function getImage()
    {
        return null;
    }
}

<?php

namespace Stuvvion\Bagisto\Providers;

use Illuminate\Support\ServiceProvider;

class StuvvionServiceProvider extends ServiceProvider
{
    public function register()
    {
        $this->mergeConfigFrom(__DIR__.'/../Config/payment-methods.php', 'payment_methods');
        $this->mergeConfigFrom(__DIR__.'/../Config/system.php', 'core');
    }

    public function boot()
    {
        $this->loadRoutesFrom(__DIR__.'/../Http/routes.php');
    }
}

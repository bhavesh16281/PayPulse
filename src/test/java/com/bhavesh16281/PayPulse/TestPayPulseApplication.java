package com.bhavesh16281.PayPulse;

import org.springframework.boot.SpringApplication;

public class TestPayPulseApplication {

	public static void main(String[] args) {
		SpringApplication.from(PayPulseApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}

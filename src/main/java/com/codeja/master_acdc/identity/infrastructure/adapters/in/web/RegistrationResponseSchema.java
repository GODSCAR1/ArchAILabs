package com.codeja.master_acdc.identity.infrastructure.adapters.in.web;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

record RegistrationResponseSchema(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id) {}

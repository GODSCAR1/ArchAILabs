workspace "Tienda online de electrónica" "Contexto, contenedores, componentes y flujos de la tienda" {
    !identifiers hierarchical

    configuration {
        scope softwaresystem
    }

    properties {
        // Las decisiones viven en docs/adr/ (formato propio, no adr-tools) y se enlazan desde README.md: no se duplican aquí.
        "structurizr.inspection.model.softwaresystem.decisions" "ignore"
    }

    model {
        cliente = person "Cliente" "Compra productos y consulta o cancela sus pedidos."
        gestor = person "Gestor de catálogo" "Gestiona productos, precios de venta, promociones y cupones."
        operario = person "Operario de almacén" "Gestiona mercancía, preparación de pedidos y revisión de devoluciones."
        analista = person "Analista de fraude" "Revisa pedidos retenidos por sospecha de fraude."
        contable = person "Contable" "Gestiona pérdidas por fraude y decisiones de reembolso."
        agente = person "Agente de atención" "Atiende incidencias y devoluciones de clientes."
        administrador = person "Administrador" "Gestiona cuentas de usuario y descarga exportaciones."

        transportista = softwareSystem "Transportista" "Recoge y entrega envíos y devoluciones." "External,Futuro"
        fabricante = softwareSystem "Fabricante o proveedor" "Comunica alertas de seguridad sobre productos." "External,Futuro"
        correo = softwareSystem "Proveedor de correo y SMS" "Envía comunicaciones a clientes." "External,Futuro"

        tienda = softwareSystem "Tienda online" "Gestiona el catálogo, los pedidos, el inventario y el acceso a la tienda." {
            !docs README.md
            api = container "Aplicación de la tienda" "Expone la API y ejecuta los módulos de la tienda." "Spring Boot 4.1.1, Java 25" {
                inventario = component "Inventario" "Saldos y reservas de stock." "Java / Spring"
                pedidos = component "Pedidos" "Ciclo versionado del pedido; incluye pagos y riesgo, historial append-only, outbox de eventos, SAGA de checkout con su outbox de comandos y relay." "Java / Spring"
                precios = component "Precios y promociones" "Cálculo de importes y gestión de promociones." "Java"
                identidad = component "Identidad y acceso" "Cuentas, autenticación y autorización." "Java / Spring Security"
                facturacion = component "Facturación" "Emite y conserva una factura simulada, no fiscal, por compra; participante del checkout con contrato Kafka y outbox propios." "Java / Spring"
                exportaciones = component "Exportaciones" "Descarga de archivos; módulo técnico, no bounded context." "Java / Spring"
            }
            gateway = container "Gateway" "Punto de entrada HTTP sin dominio." "Spring Cloud Gateway, Java 25"
            catalogo = container "Servicio de catálogo" "Productos, precios de venta y disponibilidad visible." "Spring Boot 4.1.1, Java 25"
            pagos = container "Servicio de pagos" "Simula la autorización y el cobro de la pasarela, anula el checkout y conserva sus resultados idempotentes." "Spring Boot 4.1.1, Java 25"
            postgres = container "PostgreSQL" "Guarda pedidos, intentos, saldos, cuentas y autorizaciones de la pasarela en esquemas propios." "PostgreSQL 17" "Database"
            mongo = container "MongoDB" "Guarda Catálogo y, en la base ordering, vistas independientes de pedidos." "MongoDB 7" "Database"
            // compose.yaml: redis-catalog y redis-ordering
            redis = container "Redis de catálogo" "Guarda la caché de fichas y distribuye invalidaciones mediante pub/sub." "Redis 7" "Database"
            redisSesiones = container "Redis de sesiones" "Guarda las versiones de sesión de Identidad." "Redis 7" "Database"
            archivos = container "Archivos locales" "Contiene archivos de exportación que lee exports." "Sistema de archivos local" "Database"
            // compose.yaml: kafka; src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/OrderEventsKafkaConfiguration.java
            kafka = container "Kafka" "Conserva el historial indefinido de pedidos y los canales operativos del checkout con retención de siete días." "Apache Kafka 4.2.1"
        }

        operario -> tienda.api "Gestiona mercancía y prepara pedidos" "Protocolo por definir" "Futuro"
        analista -> tienda.api "Revisa pedidos sospechosos" "Protocolo por definir" "Futuro"
        contable -> tienda.api "Gestiona pérdidas por fraude" "Protocolo por definir" "Futuro"

        tienda.api -> transportista "Intercambia información de envíos y devoluciones" "Protocolo por definir" "Futuro"
        fabricante -> tienda.api "Comunica alertas de seguridad" "Protocolo por definir" "Futuro"
        tienda.api -> correo "Solicita comunicaciones a clientes" "Protocolo por definir" "Futuro"

        // gateway/src/main/resources/application.yaml
        cliente -> tienda.gateway "Accede a la tienda" "HTTP/JSON"
        // gateway/src/main/resources/application.yaml
        gestor -> tienda.gateway "Gestiona el catálogo" "HTTP/JSON"
        // gateway/src/main/resources/application.yaml
        agente -> tienda.gateway "Atiende pedidos" "HTTP/JSON"
        // gateway/src/main/resources/application.yaml
        administrador -> tienda.gateway "Gestiona cuentas y recupera compras" "HTTP/JSON"
        // gateway/src/main/java/com/codeja/master_acdc/gateway/GatewayRoutes.java
        tienda.gateway -> tienda.api "Reenvía pedidos, autenticación, reservas y gestión de usuarios" "HTTP/JSON"
        // gateway/src/main/resources/application.yaml
        tienda.gateway -> tienda.catalogo "Reenvía consultas y cambios de productos" "HTTP/JSON"
        // gateway/src/main/resources/application.yaml
        tienda.gateway -> tienda.pagos "Reenvía peticiones de pago" "HTTP/JSON"
        // gateway/src/main/resources/application.yaml
        tienda.gateway -> tienda.api.identidad "Obtiene claves públicas JWKS" "HTTP/JSON"
        // gateway/src/main/java/com/codeja/master_acdc/gateway/GatewayRoutes.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/in/web/OrderCommandController.java
        tienda.gateway -> tienda.api.pedidos "Reenvía la creación, consulta y cancelación de pedidos" "HTTP/JSON"
        // catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/in/web/ProductController.java
        cliente -> tienda.catalogo "Busca productos y consulta fichas" "HTTP/JSON"
        cliente -> tienda.api.identidad "Se registra, inicia sesión y renueva su sesión" "HTTP/JSON"
        cliente -> tienda.api.pedidos "Crea, consulta y cancela sus pedidos" "HTTP/JSON"
        // catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/in/web/ProductController.java
        gestor -> tienda.catalogo "Gestiona productos y precios" "HTTP/JSON"
        gestor -> tienda.api.inventario "Reserva stock" "HTTP/JSON"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/in/web/OrderSupportController.java
        agente -> tienda.api.pedidos "Consulta pedidos e historial de compra y solicita reembolsos" "HTTP/JSON"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/in/web/CheckoutCompensationController.java
        administrador -> tienda.api.pedidos "Consulta historial y relanza compensaciones atascadas" "HTTP/JSON"
        administrador -> tienda.api.identidad "Gestiona cuentas" "HTTP/JSON"
        administrador -> tienda.api.exportaciones "Descarga exportaciones" "HTTP"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/catalog/CatalogClient.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/catalog/CatalogProductsClient.java
        consultaPrecios = tienda.api.pedidos -> tienda.catalogo "Fija precios al crear (antes de la transacción) y captura nombres, con JWT del usuario" "HTTP/JSON"
        tienda.api.pedidos -> tienda.api.inventario "Libera stock legado sin compra desde OrderCancelledListener" "InventoryFacade.release (puerto publicado; evento Spring interno)" "Deuda"
        tienda.api.pedidos -> tienda.api.precios "Calcula el subtotal" "Shared kernel OrderPricing, PricingOrder y PricingLine"
        tienda.api.identidad -> tienda.api.pedidos "Implementa el actor actual" "CurrentOrderActor (puerto publicado)"
        tienda.api.identidad -> tienda.api.pedidos "Registra clientes" "CustomerRegistrationFacade.register (puerto publicado)" "Deuda"
        // catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/out/mongo/ProductMongoRepositoryAdapter.java
        tienda.catalogo -> tienda.mongo "Lee y escribe productos y disponibilidad; consulta reseñas" "Protocolo MongoDB"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/readmodel/OrderSummaryProjector.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/readmodel/MongoOrderDetails.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/readmodel/DailySalesProjector.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/readmodel/MongoOrderSupport.java
        tienda.api.pedidos -> tienda.mongo "Proyecta historial en resúmenes/detalles y ventas brutas diarias; sirve consultas sin leer agregados" "Protocolo MongoDB"
        // catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/out/cache/RedisProductDetailCache.java
        tienda.catalogo -> tienda.redis "Usa caché de fichas y distribuye invalidaciones" "RESP"
        // catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/CatalogSecurityConfiguration.java
        tienda.catalogo -> tienda.api.identidad "Obtiene claves públicas JWKS" "HTTP/JSON"
        tienda.api.inventario -> tienda.postgres "Lee y escribe saldos, versión, outbox de stock, reservas de checkout y respuestas durables" "JPA / JDBC"
        // src/main/java/com/codeja/master_acdc/billing/infrastructure/adapters/out/persistence/InvoiceRepositoryAdapter.java
        // src/main/java/com/codeja/master_acdc/billing/infrastructure/adapters/out/persistence/BillingReplyOutboxAdapter.java
        tienda.api.facturacion -> tienda.postgres "Lee y escribe facturas simuladas y su outbox de respuestas" "JDBC"
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/adapters/out/persistence/StockReservationRepositoryAdapter.java
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/adapters/out/persistence/CheckoutReplyOutboxAdapter.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/events/OrderEventsAdapter.java
        // src/main/java/com/codeja/master_acdc/ordering/application/OrderPaymentPhasesService.java
        tienda.api.pedidos -> tienda.postgres "Lee y escribe pedidos, versiones, intentos, historial, checkout_saga y checkout_command_outbox" "JPA / JDBC"
        tienda.api.identidad -> tienda.postgres "Lee y escribe cuentas y tokens" "JPA / JDBC"
        tienda.api.identidad -> tienda.redisSesiones "Lee y publica versiones de sesión" "RESP"
        tienda.api.exportaciones -> tienda.archivos "Lee archivos de exportación" "Sistema de archivos"
        // payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/adapters/out/persistence/AuthorizationPersistenceAdapter.java
        tienda.pagos -> tienda.postgres "Registra autorizaciones, pagos del checkout y su outbox en su esquema" "JPA / JDBC"
        // payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/config/PaymentsSecurityConfiguration.java
        tienda.pagos -> tienda.api.identidad "Obtiene claves públicas JWKS" "HTTP/JSON"
        // payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/config/PaymentCheckoutKafkaConfiguration.java
        // payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/adapters/in/messaging/PaymentCheckoutListener.java
        tienda.pagos -> tienda.kafka "Consume payments.checkout-commands y publica respuestas y DLT del checkout" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/OrderEventsKafkaConfiguration.java
        tienda.api.pedidos -> tienda.kafka "Declara y administra el topic ordering.order-events" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/messaging/OutboxKafkaRelay.java
        tienda.api.pedidos -> tienda.kafka "Publica los eventos pendientes del historial con clave orderId y entrega al menos una vez" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/config/InventoryStockKafkaConfiguration.java
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/adapters/out/messaging/InventoryStockKafkaRelay.java
        tienda.api.inventario -> tienda.kafka "Declara y publica inventory.stock-levels con saldo absoluto, versión y clave productId" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/config/InventoryCheckoutConfiguration.java
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/adapters/in/messaging/InventoryCheckoutCommandListener.java
        tienda.kafka -> tienda.api.inventario "Consume inventory.checkout-commands con el grupo inventory-checkout" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/inventory/infrastructure/adapters/out/messaging/InventoryCheckoutKafkaRelay.java
        tienda.api.inventario -> tienda.kafka "Publica las respuestas durables en ordering.checkout-replies con clave sagaId" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/billing/infrastructure/config/BillingCheckoutConfiguration.java
        // src/main/java/com/codeja/master_acdc/billing/infrastructure/adapters/in/messaging/BillingCommandListener.java
        tienda.kafka -> tienda.api.facturacion "Consume billing.checkout-commands con el grupo billing-checkout" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/billing/infrastructure/adapters/out/messaging/BillingCheckoutKafkaRelay.java
        tienda.api.facturacion -> tienda.kafka "Publica las respuestas durables en ordering.checkout-replies con clave sagaId" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/CheckoutConfiguration.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/in/messaging/CheckoutRepliesListener.java
        tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies con el grupo checkout-orchestrator" "Protocolo Kafka"
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/CheckoutConfiguration.java
        // src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/messaging/CheckoutCommandKafkaRelay.java
        tienda.api.pedidos -> tienda.kafka "Declara ordering.checkout-replies y su DLT y publica comandos desde checkout_command_outbox con clave sagaId" "Protocolo Kafka"
        // catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/in/messaging/StockLevelEventsListener.java
        tienda.catalogo -> tienda.kafka "Consume inventory.stock-levels con el grupo catalog-service-stock" "Protocolo Kafka"
    }

    views {
        systemContext tienda "Contexto" {
            include *
            autoLayout lr
        }
        container tienda "Contenedores" {
            include *
            autoLayout lr
        }
        component tienda.api "ComponentesAPI" {
            include *
            autoLayout lr
        }
        dynamic tienda.api "CheckoutConfirmado" "Compra aceptada, cobro autorizado y factura emitida" {
            cliente -> tienda.gateway "Crea la compra"
            tienda.gateway -> tienda.api.pedidos "Reenvía POST /api/orders"
            consultaPrecios "Fija precios y captura nombres antes de la transacción"
            tienda.api.pedidos -> tienda.api.precios "Calcula el subtotal"
            tienda.api.pedidos -> tienda.postgres "Confirma pedido, evento, SAGA y comando de reserva en la misma transacción"
            tienda.api.pedidos -> tienda.kafka "Publica el comando de reserva con clave sagaId"
            tienda.kafka -> tienda.api.inventario "Consume inventory.checkout-commands"
            tienda.api.inventario -> tienda.postgres "Reserva saldo, versión y evento de stock en una transacción"
            tienda.api.inventario -> tienda.kafka "Publica StockReserved"
            tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies"
            tienda.api.pedidos -> tienda.postgres "Avanza la SAGA a cobro y encola la captura"
            tienda.api.pedidos -> tienda.kafka "Publica el comando de captura con clave sagaId"
            tienda.pagos -> tienda.kafka "Consume payments.checkout-commands"
            tienda.pagos -> tienda.postgres "Registra el cobro en su esquema"
            tienda.pagos -> tienda.kafka "Publica PaymentCaptured"
            tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies"
            tienda.api.pedidos -> tienda.postgres "Confirma PAID, versión y evento; encola IssueInvoice en la misma transacción"
            tienda.api.pedidos -> tienda.kafka "Publica el comando de factura con clave sagaId"
            tienda.kafka -> tienda.api.facturacion "Consume billing.checkout-commands"
            tienda.api.facturacion -> tienda.postgres "Emite la factura simulada y su respuesta en una transacción"
            tienda.api.facturacion -> tienda.kafka "Publica InvoiceIssued"
            tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies"
            tienda.api.pedidos -> tienda.postgres "Marca COMPLETED; pedido PAID y stock descontado, sin liberar ni anular"
            autoLayout lr
        }
        dynamic tienda.api "CheckoutRechazado" "Compra rechazada con compensación" {
            cliente -> tienda.gateway "Crea la compra"
            tienda.gateway -> tienda.api.pedidos "Reenvía POST /api/orders"
            consultaPrecios "Fija precios y captura nombres antes de la transacción"
            tienda.api.pedidos -> tienda.postgres "Confirma pedido, evento, SAGA y comando de reserva"
            tienda.api.pedidos -> tienda.kafka "Publica el comando de reserva"
            tienda.kafka -> tienda.api.inventario "Consume inventory.checkout-commands"
            tienda.api.inventario -> tienda.kafka "Publica StockReserved"
            tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies"
            tienda.api.pedidos -> tienda.kafka "Publica el comando de captura"
            tienda.pagos -> tienda.kafka "Consume payments.checkout-commands"
            tienda.pagos -> tienda.kafka "Publica PaymentDeclined"
            tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies"
            tienda.api.pedidos -> tienda.kafka "Publica la liberación de la reserva"
            tienda.kafka -> tienda.api.inventario "Consume inventory.checkout-commands"
            tienda.api.inventario -> tienda.kafka "Publica StockReleased"
            tienda.kafka -> tienda.api.pedidos "Consume ordering.checkout-replies"
            tienda.api.pedidos -> tienda.postgres "Marca la compra FAILED y el pedido REJECTED"
            autoLayout lr
        }
        styles {
            element "Person" {
                shape Person
            }
            element "Database" {
                shape Cylinder
            }
            element "External" {
                background #999999
            }
            element "Futuro" {
                border dashed
            }
            relationship "Relationship" {
                dashed false
            }
            relationship "Futuro" {
                dashed true
            }
            relationship "Deuda" {
                color #d00000
            }
        }
    }
}

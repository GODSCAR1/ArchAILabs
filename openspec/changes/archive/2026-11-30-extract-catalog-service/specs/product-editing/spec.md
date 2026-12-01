# Spec Delta

## REMOVED Requirements

### Requirement: La proyección de stock invalida solo las fichas modificadas
**Reason**: ADR 0017 separa el recorrido entre dos servicios; la prueba de punta a punta llegará en el paso 6 del lab con Compose.
**Migration**: Los contratos de invalidación y publicación periódica se comprueban por separado en `catalog-service-integration`.

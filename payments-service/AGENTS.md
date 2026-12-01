# payments-service

No modifiques código fuera de este directorio.

Esta regla vale cuando la tarea es de payments-service. Si la tarea es de la raíz u otro servicio,
manda el `AGENTS.md` de ese directorio; no se modifica payments-service salvo autorización expresa.

Payments-service simula la pasarela y es dueño de sus autorizaciones en el esquema `payments`.
No accede a la persistencia de otros servicios.

Ejecuta el pipeline desde `payments-service/`:

```bash
bash ./mvnw -B verify
```

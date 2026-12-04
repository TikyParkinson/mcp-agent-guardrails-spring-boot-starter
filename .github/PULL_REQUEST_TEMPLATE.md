## Resumen

<!-- Describe el cambio y enlaza la issue que cierra. Sustituye N por su número. -->

Closes #N

## Tipo de cambio

- [ ] `feat` — nueva funcionalidad
- [ ] `fix` — corrección
- [ ] `deps` — actualización de dependencias (GA verificada en Maven Central)
- [ ] `docs` / `test` / `refactor` / `build` / `ci` / `chore`

## Comprobaciones

- [ ] Los commits siguen [docs/COMMIT_CONVENTIONS.md](../docs/COMMIT_CONVENTIONS.md).
- [ ] He ejecutado las pruebas pertinentes; `mvn verify` pasa localmente o he explicado por qué no pude ejecutarlo.
- [ ] No hay imports de Spring en `domain` ni `application` (ARCHITECTURE.md §3).
- [ ] He actualizado las especificaciones si cambiaron contratos y los README si cambiaron propiedades o puertos; o he indicado que no aplica.
- [ ] He actualizado `CHANGELOG.md` bajo `[Unreleased]` cuando corresponde, o he explicado por qué no aplica.

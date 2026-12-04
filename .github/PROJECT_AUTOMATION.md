# Automatización del proyecto personal

El [proyecto privado](https://github.com/users/TikyParkinson/projects/2) organiza el
trabajo del repositorio. Sus issues siguen siendo públicas: no publiques vulnerabilidades,
credenciales ni detalles sensibles; utiliza [SECURITY.md](../SECURITY.md).

## Activación de Actions

1. Crea un PAT clásico específico con caducidad y los scopes **`project`** y **`repo`**.
   GitHub recomienda un PAT para proyectos personales; `GITHUB_TOKEN` no puede acceder al
   proyecto. La cuenta del token debe tener acceso de escritura al proyecto y al repositorio.
2. En el repositorio, abre **Settings → Secrets and variables → Actions → New repository
   secret**. Nómbralo `PROJECT_TOKEN` y pega el token en el formulario de GitHub, no en un
   archivo, una issue, un PR o un chat.
3. La rama con estos archivos debe fusionarse mediante PR en la rama predeterminada
   `develop`. Los eventos `issues` y `pull_request_target` usan los workflows y el script
   de la rama predeterminada, no los de un PR todavía sin fusionar.
4. Después del merge, comprueba los primeros eventos en **Actions**: una issue nueva debe
   aparecer en Backlog y un PR no borrador debe aparecer en In review. Revisa los errores
   de permisos o de configuración sin imprimir ni compartir el token.

Los workflows usan el número del proyecto y consultan los IDs reales del proyecto, del campo
`Status` y de sus opciones mediante GraphQL. El workflow de PR usa `pull_request_target`,
pero obtiene exclusivamente el código de la rama predeterminada; no ejecuta código de la
rama del PR ni interpola títulos o descripciones en comandos. El workflow de pruebas usa
`pull_request`, sin `PROJECT_TOKEN`.

### Interacciones y límites

- Configura como se indica abajo el workflow integrado **Item added to project**: si pone
  Backlog a un PR después de que Actions lo haya puesto en In review, el último escritor gana.
  Desactivarlo evita esa carrera; los dos workflows de Actions establecen el estado.
- El auto-add integrado puede añadir el mismo elemento antes que Actions. El script reutiliza
  el elemento y preserva el estado ya elegido en issues. No cambia PR cerrados o en borrador.
  Al no existir una operación atómica entre leer el estado y escribirlo, una transición
  simultánea posterior todavía puede requerir comprobación.
- Los eventos generados por workflows con `GITHUB_TOKEN` generalmente no activan otros
  workflows. El auto-add integrado puede incorporar esos elementos, pero, con **Item added**
  desactivado, pueden quedar sin estado; revísalos en la vista sin Status o usa un token de
  GitHub App/PAT para el evento creador si está autorizado. El auto-add no incorpora
  retroactivamente los elementos existentes.
- En cada cierre de iteración de cuatro semanas, publica una actualización de estado. Un hito
  de versión no implica que la iteración deba terminar con una publicación.

## Checklist manual del proyecto

Abre el [proyecto](https://github.com/users/TikyParkinson/projects/2). Las vistas y filtros
ya están creados por API; los siguientes detalles no se han configurado automáticamente.

### Vistas

1. **Backlog**: abre la pestaña **Backlog**; verifica el filtro `status:Backlog,Ready`.
   Pulsa **View → Sort → Priority**, elige la dirección que deje Alta antes que Media y Baja,
   y pulsa **Save changes**.
2. **Iteración actual**: abre esa pestaña; verifica `iteration:@current`. En **View → Column
   field**, selecciona **Status**. En el menú `…` de la columna **In progress**, pulsa
   **Set column limit**, escribe `1` y pulsa **Save**; guarda la vista. Es un aviso visual,
   no un bloqueo. La primera iteración empieza el 7 de diciembre de 2026.
3. **Roadmap**: abre la pestaña y verifica `label:"type: epic"`. En **Date fields** selecciona
   **Target date** como fecha objetivo. Si la interfaz requiere también un campo de inicio,
   prueba el campo **Iteration** para el inicio; no crees ni dupliques otra fecha. Comprueba
   que la Epic #35 aparezca en la línea temporal. Si GitHub no acepta esa combinación, usa
   los marcadores de **Target date** o la tabla y deja pendiente la vista temporal completa.
4. **Bugs / Triage**: verifica el filtro `label:"type: bug",needs-triage`, que combina las
   dos etiquetas con OR. Guarda cualquier ajuste.

### Workflows integrados

1. En el proyecto abre `… → Workflows`. En **Item closed**, comprueba que las issues cerradas
   pasan a **Done**; en **Pull request merged**, comprueba que los PR fusionados pasan a
   **Done**. Ambos aparecen habilitados inicialmente, pero verifica la opción tras renombrar
   Status.
2. Tras fusionar los workflows de Actions, abre **Item added to project** y desactívalo para
   evitar que su Backlog sobrescriba el In review del PR. Revisa la limitación anterior para
   issues creadas por otros workflows.
3. En **Auto-add to project → Edit**, selecciona el repositorio
   `TikyParkinson/mcp-agent-guardrails-spring-boot-starter`, escribe `is:issue,pr is:open`
   en **Filters** y pulsa **Save and turn on workflow**. El filtro afecta a creaciones y
   actualizaciones posteriores, no añade retroactivamente todos los elementos existentes.
4. Revisa **Auto-close issue** antes de usarlo: si permanece activado, mover una issue a Done
   puede cerrarla. GitHub también muestra **Pull request linked to issue** y **Auto-add
   sub-issues to project**; revisa sus opciones para evitar cambios inesperados de estado.
5. Si aceptas perder esos elementos en los gráficos, abre **Auto-archive items → Edit**, usa
   `is:closed updated:<@today-4w` y pulsa **Save and turn on workflow**. Esta es una
   aproximación: filtra por cierre y última actualización, no por el tiempo en Status Done;
   puede incluir cierres no planificados o PR cerrados sin merge. Para conservar el histórico,
   deja el autoarchivado desactivado y revisa manualmente.

### Insights

1. Pulsa el icono **Insights** del proyecto → **New chart**; nómbralo `Elementos por estado`.
   En **Configure**, selecciona un gráfico de barras o columnas y **X-axis → Status**, con
   conteo de elementos; pulsa **Save changes**.
2. En **Insights**, abre **Burn up**. Filtra por `iteration:@current` para ver la iteración
   vigente o por `iteration:"Iteración 1"` para conservar una iteración concreta. Guarda una
   copia si la interfaz ofrece esa opción; el eje temporal refleja issues cerradas y PR
   fusionados, no puntos de historia necesariamente. Los elementos archivados o eliminados no
   aparecen en Insights.

## Comprobaciones locales

```shell
python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v
ruby -e 'require "yaml"; ARGV.each { |path| YAML.load_file(path) }' .github/ISSUE_TEMPLATE/*.yml .github/workflows/project-*.yml
```

Las pruebas usan respuestas sintéticas y no necesitan token ni modifican GitHub. Una prueba
real de extremo a extremo requiere un secret válido, la fusión a `develop` y eventos nuevos.

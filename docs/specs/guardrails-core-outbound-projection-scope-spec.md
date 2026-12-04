# Alcance de la proyección de resultados MCP

Los adaptadores MCP síncrono y asíncrono usan la misma proyección acotada de resultados. Si la
proyección no se puede completar, ambos devuelven un error cuando algún guardrail puede inspeccionar
la herramienta. Si todos los guardrails la excluyen, ambos devuelven por identidad el resultado
original. Una proyección que se completa sigue la evaluación habitual y conserva su traza.

`ResultGuardrail.appliesTo(ToolName)` devuelve `true` por defecto. Un guardrail puede devolver
`false` solo para una herramienta cuyo resultado siempre recibiría `PassThrough`, con
independencia de su contenido. Injection Guard usa para este fin su lista de herramientas
monitorizadas. Una lista vacía mantiene la inspección para todas las herramientas.

`ResultGuardrailChain.canPassUnprojected(ToolName)` permite entregar un resultado fuera del
presupuesto solo cuando todos los guardrails excluyen la herramienta. Un caso de uso de
evaluación personalizado mantiene el bloqueo por defecto. El decorador del Starter conserva
la respuesta de la cadena y registra `RESULT_BLOCKED` solo cuando el adaptador bloquea.

package org.example;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guarda de regresión del issue #161 (Hackton-2026) en este backend: el doble
 * toque en una tecla del teclado de cobro no debe hacer zoom en Safari
 * (iPhone), pero el zoom con dos dedos (pellizco) y el zoom de accesibilidad
 * al 200 % deben seguir funcionando. Espejo local de la prueba agregada en el
 * PR #200 de Hackton-2026, adaptada a los recursos de este proyecto
 * (hakaton.css en lugar de web/estilos.css).
 *
 * También guarda el intervalo de consulta del aviso de pago del issue #79:
 * la web consulta el estado del cobro cada 2 segundos para avisar en <3 s.
 */
class PwaDoubleTapZoomTest {

    private static String resource(String name) throws Exception {
        try (InputStream in = PwaDoubleTapZoomTest.class.getResourceAsStream(name)) {
            assertNotNull(in, "falta el recurso web " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void testDobleToqueEnElTecladoNoHaceZoomYPellizcoSigue() throws Exception {
        String css = resource("/hakaton.css");
        String html = resource("/index.html");
        String js = resource("/app.js");

        // Las teclas del teclado de cobro son <button data-key="..."> (charge()
        // en app.js), así que la regla debe aplicar a button: desactiva el
        // gesto de doble toque (zoom) sin tocar el pellizco.
        assertTrue(Pattern.compile("button\\s*\\{[^}]*touch-action:\\s*manipulation").matcher(css).find(),
                "#161: button debe tener touch-action: manipulation para que el doble toque en una tecla no haga zoom");
        assertTrue(js.contains("data-key="),
                "#161: las teclas del teclado de cobro deben seguir siendo botones (data-key)");

        // El viewport no debe bloquear el zoom con dos dedos ni el zoom de
        // accesibilidad (maximum-scale / user-scalable=no quedan prohibidos).
        assertTrue(html.contains("width=device-width"), "#161: falta el viewport responsivo");
        assertFalse(html.contains("user-scalable=no"),
                "#161: user-scalable=no bloquea el zoom de accesibilidad y no debe usarse");
        assertFalse(html.contains("maximum-scale"),
                "#161: maximum-scale bloquea el zoom de accesibilidad y no debe usarse");
    }

    @Test
    void avisoDePagoConsultaCada2Segundos() throws Exception {
        String js = resource("/app.js");
        assertTrue(js.contains("setInterval(refreshActiveCharge,2000)"),
                "#79: la consulta del estado del cobro debe ser cada 2000 ms para avisar el pago en menos de 3 s");
    }
}

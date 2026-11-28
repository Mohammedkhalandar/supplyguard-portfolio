package com.supplyguard.operations;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EmailTemplateRendererTest {
    @Test
    void rendersOnlyGenericTenantSafeContent() {
        var renderer=new EmailTemplateRenderer("SUPPLYGUARD <notify@example.test>","https://app.example.test");
        var message=renderer.render("DOCUMENT_CORRECTIONS","person@example.test");
        assertThat(message.subject()).contains("changes are requested");
        assertThat(message.text()).contains("https://app.example.test").doesNotContain("supplier", "document-id", "bearer", "token");
        assertThat(message.html()).contains("https://app.example.test").doesNotContain("person@example.test");
    }

    @Test
    void rendersSpanishFromVerifiedLocaleWithoutAddressOrTenantData() {
        var renderer=new EmailTemplateRenderer("SUPPLYGUARD <notify@example.test>","https://app.example.test");
        var message=renderer.render("DOCUMENT_CORRECTIONS","persona@example.test","es");
        assertThat(message.subject()).isEqualTo("Se solicitaron cambios en documentos del proveedor");
        assertThat(message.text()).contains("Inicie sesión en SUPPLYGUARD").doesNotContain("persona@example.test");
        assertThat(message.html()).contains("Abrir SUPPLYGUARD").doesNotContain("persona@example.test");
    }
}

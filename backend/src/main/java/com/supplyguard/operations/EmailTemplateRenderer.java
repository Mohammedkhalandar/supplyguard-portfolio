package com.supplyguard.operations;

import java.net.URI;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class EmailTemplateRenderer {
    private final String from;
    private final String appUrl;

    EmailTemplateRenderer(
        @Value("${supplyguard.email.from:}") String from,
        @Value("${supplyguard.email.app-url:${supplyguard.frontend-origin:http://localhost:5173}}") String appUrl) {
        this.from=from;
        URI uri=URI.create(appUrl);
        boolean localHttp="http".equalsIgnoreCase(uri.getScheme()) && ("localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
        if ((!"https".equalsIgnoreCase(uri.getScheme()) && !localHttp) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null)
            throw new IllegalArgumentException("Email application URL must be an HTTPS origin (HTTP is allowed only on loopback)." );
        this.appUrl=appUrl;
    }

    EmailMessage render(String kind, String recipient) {
        return render(kind,recipient,"en");
    }

    EmailMessage render(String kind, String recipient,String locale) {
        boolean spanish="es".equals(locale);
        String title=switch(kind) {
            case "EVIDENCE_EXPIRING" -> spanish?"La evidencia del proveedor está por vencer":"Supplier evidence is expiring";
            case "EVIDENCE_EXPIRED" -> spanish?"La evidencia del proveedor venció":"Supplier evidence has expired";
            case "REVIEWER_ASSIGNED" -> spanish?"Tiene una revisión de proveedor asignada":"A supplier review is assigned to you";
            case "DOCUMENT_CORRECTIONS" -> spanish?"Se solicitaron cambios en documentos del proveedor":"Supplier document changes are requested";
            case "INVITATION_CREATED" -> spanish?"Hay una actualización de incorporación de proveedor":"A supplier onboarding update is available";
            case "STEP_APPROVED" -> spanish?"Cambió el estado de aprobación del proveedor":"Supplier approval status changed";
            case "STEP_REJECTED" -> spanish?"La aprobación del proveedor requiere atención":"Supplier approval requires attention";
            case "STEP_CHANGES_REQUESTED" -> spanish?"Se solicitaron cambios en la aprobación del proveedor":"Supplier approval changes are requested";
            case "SUPPLIER_SUSPENDED" -> spanish?"Cambió el estado del proveedor":"Supplier status changed";
            default -> spanish?"Hay una notificación de SUPPLYGUARD disponible":"A SUPPLYGUARD notification is available";
        };
        String action=spanish?"Inicie sesión en SUPPLYGUARD para revisar esta actualización:":"Sign in to SUPPLYGUARD to review this update:";
        String link=spanish?"Abrir SUPPLYGUARD":"Open SUPPLYGUARD";
        String text=title+". "+action+" "+appUrl;
        String safeUrl=appUrl.replace("&","&amp;").replace("\"","&quot;").replace("<","&lt;").replace(">","&gt;");
        String html="<p>"+title+".</p><p>"+action+"</p><p><a href=\""+safeUrl+"\">"+link+"</a></p>";
        return new EmailMessage(from,List.of(recipient),title,html,text);
    }
}

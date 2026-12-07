package org.example;

import java.math.BigDecimal;

interface PeyGateway {
    PeyQr createQr(BigDecimal amount, String concept, String chargeId, int expirationSeconds, String reference);
}

record PeyQr(String id, String qrString, String qrImage) {
}
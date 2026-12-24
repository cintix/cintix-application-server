package dk.cintix.application.server.modules.security;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.security.services.domain.models.SignedBy;

/**
 * Default certificate validity must be three years in days, not 365 days.
 */
public class SignedByTest {

    public void runAll() {
        defaultValidity_isThreeYearsInDays();
    }

    public void defaultValidity_isThreeYearsInDays() {
        // Arrange
        SignedBy signedBy = new SignedBy();

        // Act
        long validity = signedBy.getValidity();

        // Assert
        TestSupport.assertEquals(1095L, validity, "Default validity should be 3 * 365 days");
    }
}

package com.garfiec.librechat.core.network.api

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NostromoObjectivesApiTest {
    private val denial = """{"status":"DENIED","authority":false,"retrySafe":false,"reason":"LOCAL_APPROVAL_REQUIRED"}"""

    @Test
    fun onlyExactPreDispatchDenialIsRecognized() {
        assertNotNull(projectPhysicalApprovalDenial(403, denial))
        assertNull(projectPhysicalApprovalDenial(401, denial))
        assertNull(projectPhysicalApprovalDenial(503, denial))
        assertNull(projectPhysicalApprovalDenial(403, null))
        assertNull(projectPhysicalApprovalDenial(403, "<html>Denied</html>"))
        assertNull(projectPhysicalApprovalDenial(403, denial.replace("false", "true")))
        assertNull(projectPhysicalApprovalDenial(403, denial.replace("false", "\"false\"")))
        assertNull(projectPhysicalApprovalDenial(403, denial.replace("LOCAL_APPROVAL_REQUIRED", "OTHER")))
        assertNull(projectPhysicalApprovalDenial(403, denial.dropLast(1) + ""","extra":true}"""))
    }
}

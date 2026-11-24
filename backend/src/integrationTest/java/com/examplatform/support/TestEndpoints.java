package com.examplatform.support;

/** Read access to the test controller's invocation counter from other test packages. */
public final class TestEndpoints {

    private TestEndpoints() {
    }

    public static int echoInvocations() {
        return TestEndpointsController.ECHO_INVOCATIONS.get();
    }
}

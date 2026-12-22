@unit
Feature: The liveness check sees what the reconciler was given (PHEE-575)

  Background:
    Given the Kubernetes mock server is running
    And the paymenthub namespace exists

  Scenario: A reconciled CR's generation is recorded
    Given a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled true
    And the CR "paymenthub-ee-connector-channel" is at generation 3
    When the operator reconciles the CR "paymenthub-ee-connector-channel"
    Then the liveness check counts the CR "paymenthub-ee-connector-channel" at generation 3 as reconciled

  Scenario: A disabled CR's generation is recorded too
    Given a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled false
    And the CR "paymenthub-ee-connector-channel" is at generation 2
    When the operator reconciles the CR "paymenthub-ee-connector-channel"
    Then the liveness check counts the CR "paymenthub-ee-connector-channel" at generation 2 as reconciled

  Scenario: A CR being deleted has its generation recorded by the cleanup
    Given a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled true
    And the CR "paymenthub-ee-connector-channel" is at generation 4
    When the operator cleans up the CR "paymenthub-ee-connector-channel"
    Then the liveness check counts the CR "paymenthub-ee-connector-channel" at generation 4 as reconciled

@unit
Feature: The main container's imagePullPolicy (spec.imagePullPolicy)

  Background:
    Given the Kubernetes mock server is running
    And the paymenthub namespace exists

  Scenario: The CR's policy is set on the main container
    Given a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled true
    And the CR "paymenthub-ee-connector-channel" has imagePullPolicy "IfNotPresent"
    When the operator reconciles the CR "paymenthub-ee-connector-channel"
    Then the Deployment "paymenthub-ee-connector-channel" has imagePullPolicy "IfNotPresent"

  Scenario: Without the field, no policy is set and Kubernetes' default applies
    Given a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled true
    When the operator reconciles the CR "paymenthub-ee-connector-channel"
    Then the Deployment "paymenthub-ee-connector-channel" sets no imagePullPolicy

  Scenario: A changed policy is applied on the next reconcile
    Given a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled true
    And the CR "paymenthub-ee-connector-channel" has imagePullPolicy "IfNotPresent"
    When the operator reconciles the CR "paymenthub-ee-connector-channel"
    And the CR "paymenthub-ee-connector-channel" has imagePullPolicy "Always"
    And the operator reconciles the CR "paymenthub-ee-connector-channel"
    Then the Deployment "paymenthub-ee-connector-channel" has imagePullPolicy "Always"

  Scenario: A local build keeps the policy
    Given the operator runs with LOCALDEV_ENABLED true
    And a PaymentHubDeployment CR named "paymenthub-ee-connector-channel" with enabled true
    And the CR "paymenthub-ee-connector-channel" has imagePullPolicy "IfNotPresent"
    And the CR "paymenthub-ee-connector-channel" runs from local jar "/app/build/libs/app.jar" in "/home/dev/paymenthub-ee-connector-channel"
    When the operator reconciles the CR "paymenthub-ee-connector-channel"
    Then the Deployment "paymenthub-ee-connector-channel" has imagePullPolicy "IfNotPresent"

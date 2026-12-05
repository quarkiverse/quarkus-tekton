package io.quarkiverse.tekton.deployment.devservices;

import static io.quarkiverse.tekton.deployment.devservices.Utils.*;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.jboss.logging.Logger;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.Ingress;
import io.fabric8.kubernetes.api.model.networking.v1.IngressBuilder;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.LocalPortForward;
import io.quarkus.deployment.builditem.Startable;

/**
 * Installs Tekton (ingress controller, pipelines, dashboard) on the cluster started by the Kubernetes dev service.
 * <p>
 * It does not own any container: the connection details of the cluster are injected, before {@link #start()} is called,
 * from the configuration produced by the Kubernetes dev service.
 */
public class TektonDevService implements Startable {
    private static final Logger LOG = Logger.getLogger(TektonDevService.class);

    private static final String TEKTON_DASHBOARD_NAME = "tekton-dashboard";

    private final TektonDevServiceConfig tektonConfig;

    private String apiServerUrl;
    private String caCertData;
    private String clientCertData;
    private String clientKeyData;
    private String clientKeyAlgo;

    private KubernetesClient client;
    private LocalPortForward portForward;

    public TektonDevService(TektonDevServiceConfig tektonConfig) {
        this.tektonConfig = tektonConfig;
    }

    public void setApiServerUrl(String apiServerUrl) {
        this.apiServerUrl = apiServerUrl;
    }

    public void setCaCertData(String caCertData) {
        this.caCertData = caCertData;
    }

    public void setClientCertData(String clientCertData) {
        this.clientCertData = clientCertData;
    }

    public void setClientKeyData(String clientKeyData) {
        this.clientKeyData = clientKeyData;
    }

    public void setClientKeyAlgo(String clientKeyAlgo) {
        this.clientKeyAlgo = clientKeyAlgo;
    }

    public String getControllerNamespace() {
        return tektonConfig.controllerNamespace();
    }

    /**
     * @return a kubeconfig YAML giving access to the cluster where Tekton has been installed.
     */
    public String getKubeConfig() {
        return """
                apiVersion: v1
                kind: Config
                clusters:
                - name: tekton-devservice
                  cluster:
                    server: "%s"
                    certificate-authority-data: "%s"
                users:
                - name: tekton-devservice
                  user:
                    client-certificate-data: "%s"
                    client-key-data: "%s"
                contexts:
                - name: tekton-devservice
                  context:
                    cluster: tekton-devservice
                    user: tekton-devservice
                    namespace: default
                current-context: tekton-devservice
                """.formatted(apiServerUrl, caCertData, clientCertData, clientKeyData);
    }

    @Override
    public void start() {
        if (tektonConfig.debugEnabled()) {
            LOG.infof(">>> Kubernetes API URL: %s", apiServerUrl);
        }

        // Create the Kubernetes client using the configuration exposed by the Kubernetes dev service
        client = new KubernetesClientBuilder()
                .withConfig(new ConfigBuilder()
                        .withMasterUrl(apiServerUrl)
                        .withCaCertData(caCertData)
                        .withClientCertData(clientCertData)
                        .withClientKeyData(clientKeyData)
                        .withClientKeyAlgo(clientKeyAlgo)
                        .withNamespace("default")
                        .build())
                .build();

        // Pass the configuration parameters to the utility class
        setConfig(tektonConfig);
        setKubernetesClient(client);

        // Install the ingress controller
        List<HasMetadata> items = client.load(fetchIngressResourcesFromURL(tektonConfig.ingress().version())).items();
        LOG.info("Deploying the ingress controller resources ...");
        for (HasMetadata item : items) {
            var res = client.resource(item).create();
            assertNotNull(res);
        }

        waitTillPodSelectedByLabelsIsReady(
                Map.of(
                        "app.kubernetes.io/name", "ingress-nginx",
                        "app.kubernetes.io/component", "controller"),
                "ingress-nginx");

        var TEKTON_CONTROLLER_NAMESPACE = tektonConfig.controllerNamespace();
        // Install the Tekton resources from the YAML manifest file
        items = client.load(fetchTektonResourcesFromURL(tektonConfig.version())).items();
        LOG.info("Deploying the tekton resources ...");
        for (HasMetadata item : items) {
            var res = client.resource(item).create();
            assertNotNull(res);
        }

        // Waiting till the Tekton pods are ready/running ...
        waitTillPodSelectedByLabelsIsReady(
                Map.of("app.kubernetes.io/name", "controller",
                        "app.kubernetes.io/part-of", "tekton-pipelines"),
                TEKTON_CONTROLLER_NAMESPACE);

        // Install the latest release of the Tekton dashboard
        items = client.load(fetchTektonDashboardResourcesFromURL()).items();
        LOG.info("Deploying the tekton dashboard resources ...");
        for (HasMetadata item : items) {
            var res = client.resource(item).inNamespace(TEKTON_CONTROLLER_NAMESPACE).create();
            assertNotNull(res);
        }

        // Waiting till the Tekton dashboard pod is ready/running ...
        waitTillPodSelectedByLabelsIsReady(
                Map.of("app.kubernetes.io/name", "dashboard",
                        "app.kubernetes.io/part-of", "tekton-dashboard"),
                TEKTON_CONTROLLER_NAMESPACE);

        // Create the Tekton dashboard ingress route
        LOG.info("Creating the ingress route for the tekton dashboard ...");
        Ingress tektonIngressRoute = new IngressBuilder()
        // @formatter:off
                .withNewMetadata()
                  .withName("tekton-ui")
                  .withNamespace(TEKTON_CONTROLLER_NAMESPACE)
                .endMetadata()
                .withNewSpec()
                  .addNewRule()
                    .withHost(tektonConfig.hostName())
                    .withNewHttp()
                      .addNewPath()
                        .withPath("/")
                        .withPathType("Prefix") // This field is mandatory
                        .withNewBackend()
                          .withNewService()
                            .withName(TEKTON_DASHBOARD_NAME)
                            .withNewPort().withNumber(9097).endPort()
                          .endService()
                        .endBackend()
                      .endPath()
                    .endHttp()
                  .endRule()
                .endSpec()
                .build();
                // @formatter:on
        client.resource(tektonIngressRoute).create();

        if (tektonConfig.ingress().portForwardEnabled()) {
            // Port-forward the traffic from host port to pod's container's port
            Pod tektonDashboardPod = client.pods()
                    .inNamespace(TEKTON_CONTROLLER_NAMESPACE)
                    .withLabels(Map.of("app.kubernetes.io/name", "dashboard",
                            "app.kubernetes.io/part-of", TEKTON_DASHBOARD_NAME))
                    .list().getItems().get(0);

            LOG.info("Launch Port Forward ...");
            portForward = client.pods()
                    .resource(tektonDashboardPod)
                    .portForward(9097, Integer.parseInt(tektonConfig.hostPort()));
            LOG.infof("Pod's container port: %d forwarded to the host port: %d", 9097, portForward.getLocalPort());
        }

        if (tektonConfig.debugEnabled()) {
            // List the pods running under the Tekton controller namespace
            client.resources(Pod.class)
                    .inNamespace(TEKTON_CONTROLLER_NAMESPACE)
                    .list().getItems().stream().forEach(p -> {
                        LOG.infof("Pod : %s, status: %s", p.getMetadata().getName(),
                                p.getStatus().getConditions().get(0).getStatus());
                    });
        }
    }

    @Override
    public String getConnectionInfo() {
        return apiServerUrl;
    }

    @Override
    public String getContainerId() {
        // Tekton runs on the cluster owned by the Kubernetes dev service: there is no container of our own
        return null;
    }

    @Override
    public void close() throws IOException {
        LOG.info("Closing the tekton dev service ...");
        if (portForward != null) {
            portForward.close();
        }
        if (client != null) {
            client.close();
        }
    }
}

/**
  * MIT License
  *
  * Copyright (c) 2017 Rik Turnbull
  *
  * Permission is hereby granted, free of charge, to any person obtaining a copy
  * of this software and associated documentation files (the "Software"), to deal
  * in the Software without restriction, including without limitation the rights
  * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
  * copies of the Software, and to permit persons to whom the Software is
  * furnished to do so, subject to the following conditions:
  *
  * The above copyright notice and this permission notice shall be included in all
  * copies or substantial portions of the Software.
  *
  * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
  * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
  * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
  * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
  * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
  * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
  * SOFTWARE.
  */
package hudson.plugins.awsparameterstore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.hudson.plugins.folder.properties.FolderCredentialsProvider.FolderCredentialsProperty;
import com.cloudbees.jenkins.plugins.awscredentials.AWSCredentialsImpl;
import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.cloudbees.plugins.credentials.domains.DomainCredentials;
import com.sun.net.httpserver.HttpServer;

import hudson.EnvVars;
import hudson.Launcher;
import hudson.model.AbstractBuild;
import hudson.model.BuildListener;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.Result;
import hudson.model.StringParameterDefinition;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import jenkins.model.ModifiableTopLevelItemGroup;

import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestBuilder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Tests for {@link AwsParameterStoreBuildWrapper} in a running Jenkins.
 *
 * @author Rik Turnbull
 *
 */
@WithJenkins
class AwsParameterStoreBuildWrapperTest {

  private static final String SECRET_PARAMETERS = """
    {"Parameters":[
      {"Name":"/service/secret","Type":"SecureString","Value":"s3cret-value"},
      {"Name":"/service/key","Type":"SecureString","Value":"first-key-line\\nsecond-key-line"},
      {"Name":"/service/short","Type":"SecureString","Value":"pa55wd\\n"},
      {"Name":"/service/plain","Type":"String","Value":"plain-value"}
    ]}
    """;

  private static final String ACCESS_DENIED = "{\"__type\":\"AccessDeniedException\",\"message\":\"not authorized\"}";

  private JenkinsRule j;
  private SsmStub ssm;

  @BeforeEach
  void setUp(JenkinsRule rule) throws IOException {
    j = rule;
    ssm = new SsmStub();
  }

  @AfterEach
  void tearDown() {
    ssm.close();
  }

  @Test
  void testBlankValuesAreNull() {
    AwsParameterStoreBuildWrapper wrapper = new AwsParameterStoreBuildWrapper();
    wrapper.setCredentialsId("");
    wrapper.setPath(" ");
    wrapper.setNamePrefixes(null);
    assertNull(wrapper.getCredentialsId());
    assertNull(wrapper.getPath());
    assertNull(wrapper.getNamePrefixes());
  }

  /**
   * Test that saving the job configuration page keeps every field.
   */
  @Test
  void testConfigRoundTrip() throws Exception {
    AwsParameterStoreBuildWrapper wrapper = new AwsParameterStoreBuildWrapper();
    wrapper.setRegionName("eu-west-1");
    wrapper.setPath("/service");
    wrapper.setRecursive(true);
    wrapper.setNaming("relative");
    wrapper.setNamePrefixes("prefix1,prefix2");
    wrapper.setFailOnError(true);
    FreeStyleProject project = j.createFreeStyleProject();
    project.getBuildWrappersList().add(wrapper);

    j.configRoundtrip(project);

    j.assertEqualDataBoundBeans(wrapper, project.getBuildWrappersList().get(AwsParameterStoreBuildWrapper.class));
  }

  /**
   * Test that jobs saved by version 1.2.2 can still be loaded.
   */
  @Test
  void testLoadsJobFromEarlierVersion() throws Exception {
    String xml = """
      <project>
        <builders/>
        <publishers/>
        <buildWrappers>
          <hudson.plugins.awsparameterstore.AwsParameterStoreBuildWrapper plugin="aws-parameter-store@1.2.2">
            <credentialsId>aws-admin</credentialsId>
            <regionName>eu-west-1</regionName>
            <path>/service</path>
            <recursive>true</recursive>
            <naming>absolute</naming>
            <namePrefixes>prefix</namePrefixes>
          </hudson.plugins.awsparameterstore.AwsParameterStoreBuildWrapper>
        </buildWrappers>
      </project>
      """;
    FreeStyleProject project = (FreeStyleProject)j.jenkins.createProjectFromXML(
      "old", new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

    AwsParameterStoreBuildWrapper wrapper = project.getBuildWrappersList().get(AwsParameterStoreBuildWrapper.class);
    assertEquals("aws-admin", wrapper.getCredentialsId());
    assertEquals("eu-west-1", wrapper.getRegionName());
    assertEquals("/service", wrapper.getPath());
    assertEquals(true, wrapper.getRecursive());
    assertEquals("absolute", wrapper.getNaming());
    assertEquals("prefix", wrapper.getNamePrefixes());
    assertFalse(wrapper.isFailOnError());
  }

  /**
   * Test a pipeline using the real AWS client against a stub HTTP endpoint.
   */
  @Test
  void testPipeline() throws Exception {
    ssm.respond(200, "{\"Parameters\":[{\"Name\":\"/service/app/name1\",\"Type\":\"String\",\"Value\":\"value1\"}]}");

    j.assertLogContains("APP_NAME1 is value1", j.buildAndAssertSuccess(pipeline("""
      stage('Test') {
        echo "APP_NAME1 is ${env.APP_NAME1}"
      }
      """)));

    assertEquals(1, ssm.requests.size());
    String request = ssm.requests.get(0);
    assertTrue(request.startsWith("AmazonSSM.GetParametersByPath "), request);
    assertTrue(request.contains("Credential=test-key/"), request);
    assertTrue(request.contains("/eu-west-1/ssm/"), request);
    assertTrue(request.contains("\"Recursive\":true"), request);
    assertTrue(request.contains("\"WithDecryption\":true"), request);
  }

  /**
   * Test that only SecureString values are masked in a pipeline, including on an agent.
   */
  @Test
  void testPipelineMasksSecureStrings() throws Exception {
    j.createSlave("agent", "agent", null);
    ssm.respond(200, SECRET_PARAMETERS);

    WorkflowRun run = j.buildAndAssertSuccess(pipeline("""
      echo "secret is ${env.SECRET}"
      echo "plain is ${env.PLAIN}"
      echo "key is ${env.KEY}"
      echo "short is ${env.SHORT.trim()}."
      node('agent') {
        if(isUnix()) {
          sh 'echo "agent secret is $SECRET"'
        } else {
          bat 'echo agent secret is %SECRET%'
        }
      }
      """));

    j.assertLogContains("secret is ****", run);
    j.assertLogContains("agent secret is ****", run);
    j.assertLogContains("plain is plain-value", run);
    j.assertLogNotContains("s3cret-value", run);
    j.assertLogContains("short is ****.", run);
    j.assertLogNotContains("first-key-line", run);
    j.assertLogNotContains("second-key-line", run);
  }

  /**
   * Test that SecureString values are masked in a freestyle build, which decorates the log before fetching them.
   */
  @Test
  void testFreestyleMasksSecureStrings() throws Exception {
    ssm.respond(200, SECRET_PARAMETERS);
    FreeStyleProject project = j.createFreeStyleProject();
    project.addProperty(new ParametersDefinitionProperty(
      new StringParameterDefinition("AWS_ACCESS_KEY_ID", "test-key"),
      new StringParameterDefinition("AWS_SECRET_ACCESS_KEY", "test-secret")));
    AwsParameterStoreBuildWrapper wrapper = new AwsParameterStoreBuildWrapper();
    wrapper.setPath("/service");
    wrapper.setNaming("relative");
    project.getBuildWrappersList().add(wrapper);
    project.getBuildersList().add(new TestBuilder() {
      @Override
      public boolean perform(AbstractBuild<?, ?> build, Launcher launcher, BuildListener listener) throws IOException, InterruptedException {
        EnvVars env = build.getEnvironment(listener);
        listener.getLogger().println("secret is " + env.get("SECRET"));
        listener.getLogger().println("plain is " + env.get("PLAIN"));
        return true;
      }
    });

    FreeStyleBuild build = j.buildAndAssertSuccess(project);

    j.assertLogContains("secret is ****", build);
    j.assertLogContains("plain is plain-value", build);
    j.assertLogNotContains("s3cret-value", build);
  }

  /**
   * Test that by default problems are reported in the build log and the build continues.
   */
  @Test
  void testProblemsAreReported() throws Exception {
    ssm.respond(400, ACCESS_DENIED);
    WorkflowRun denied = j.buildAndAssertSuccess(pipeline("echo 'body ran'"));
    j.assertLogContains("WARNING: AWS Parameter Store: Cannot fetch parameters by path \"/service\": not authorized", denied);
    j.assertLogNotContains("No parameters found", denied);
    j.assertLogContains("body ran", denied);

    ssm.respond(200, "{\"Parameters\":[]}");
    WorkflowRun empty = j.buildAndAssertSuccess(pipeline("echo 'body ran'"));
    j.assertLogContains("WARNING: AWS Parameter Store: No parameters found in region eu-west-1", empty);
    j.assertLogContains("body ran", empty);
  }

  /**
   * Test that problems fail the build if failOnError is set.
   */
  @Test
  void testFailOnError() throws Exception {
    ssm.respond(400, ACCESS_DENIED);
    WorkflowRun denied = j.buildAndAssertStatus(Result.FAILURE, pipeline("echo 'body ran'", "failOnError: true"));
    j.assertLogContains("ERROR: AWS Parameter Store: Cannot fetch parameters by path \"/service\": not authorized", denied);
    j.assertLogNotContains("body ran", denied);

    ssm.respond(200, "{\"Parameters\":[]}");
    WorkflowRun empty = j.buildAndAssertStatus(Result.FAILURE, pipeline("echo 'body ran'", "failOnError: true"));
    j.assertLogContains("ERROR: AWS Parameter Store: No parameters found in region eu-west-1", empty);
  }

  /**
   * Test that credentials are found in the job's folder first, then globally.
   */
  @Test
  void testCredentials() throws Exception {
    ssm.respond(200, SECRET_PARAMETERS);
    List<Credentials> global = SystemCredentialsProvider.getInstance().getCredentials();
    global.add(new AWSCredentialsImpl(CredentialsScope.GLOBAL, "both", "global-key", "secret", null));
    global.add(new AWSCredentialsImpl(CredentialsScope.GLOBAL, "global", "global-key", "secret", null));
    global.add(new AWSCredentialsImpl(CredentialsScope.SYSTEM, "system", "system-key", "secret", null));
    Folder folder = j.createProject(Folder.class);
    folder.addProperty(new FolderCredentialsProperty(new DomainCredentials[] {
      new DomainCredentials(Domain.global(), List.of(
        new AWSCredentialsImpl(CredentialsScope.GLOBAL, "both", "folder-key", "secret", null)))
    }));

    assertCredentials(folder, "both", "folder-key");
    assertCredentials(folder, "global", "global-key");
    assertCredentials(folder, "system", "system-key");
    assertCredentials(j.jenkins, "both", "global-key");
  }

  private void assertCredentials(ModifiableTopLevelItemGroup parent, String credentialsId, String accessKeyId) throws Exception {
    ssm.requests.clear();
    j.buildAndAssertSuccess(credentialsPipeline(parent, credentialsId));
    assertTrue(ssm.requests.get(0).contains("Credential=" + accessKeyId + "/"), ssm.requests.get(0));
  }

  @Test
  void testCredentialsNotFound() throws Exception {
    WorkflowRun run = j.buildAndAssertStatus(Result.FAILURE, credentialsPipeline(j.jenkins, "missing"));
    j.assertLogContains("ERROR: AWS Parameter Store: Credentials \"missing\" not found", run);
    assertTrue(ssm.requests.isEmpty());
  }

  private WorkflowJob credentialsPipeline(ModifiableTopLevelItemGroup parent, String credentialsId) throws Exception {
    WorkflowJob job = (WorkflowJob)parent.createProject(
      j.jenkins.getDescriptorByType(WorkflowJob.DescriptorImpl.class), "job-" + credentialsId, true);
    job.setDefinition(new CpsFlowDefinition("""
      node {
        withAWSParameterStore(credentialsId: '%s', path: '/service', regionName: 'eu-west-1', failOnError: true) {
        }
      }
      """.formatted(credentialsId), true));
    return job;
  }

  private WorkflowJob pipeline(String body) throws Exception {
    return pipeline(body, "failOnError: false");
  }

  private WorkflowJob pipeline(String body, String option) throws Exception {
    WorkflowJob job = j.createProject(WorkflowJob.class);
    job.setDefinition(new CpsFlowDefinition("""
      node {
        withEnv(['AWS_ACCESS_KEY_ID=test-key', 'AWS_SECRET_ACCESS_KEY=test-secret']) {
          withAWSParameterStore(credentialsId: '', naming: 'relative', path: '/service', recursive: true, regionName: 'eu-west-1', %s) {
      """.formatted(option) + body + """
          }
        }
      }
      """, true));
    return job;
  }

  /**
   * Stub AWS Systems Manager endpoint, which the real AWS client is configured to use.
   */
  private static class SsmStub implements AutoCloseable {
    private static final String ENDPOINT_PROPERTY = "aws.endpointUrlSsm";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private volatile int status;
    private volatile String response;

    SsmStub() throws IOException {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext("/", exchange -> {
        requests.add(exchange.getRequestHeaders().getFirst("X-Amz-Target") + " " +
                     exchange.getRequestHeaders().getFirst("Authorization") + " " +
                     new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] body = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/x-amz-json-1.1");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
      });
      server.start();
      System.setProperty(ENDPOINT_PROPERTY, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    void respond(int status, String response) {
      this.status = status;
      this.response = response;
    }

    @Override
    public void close() {
      System.clearProperty(ENDPOINT_PROPERTY);
      server.stop(0);
    }
  }
}

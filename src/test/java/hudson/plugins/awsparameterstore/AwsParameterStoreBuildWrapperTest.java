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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;

import hudson.model.FreeStyleProject;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Tests for {@link AwsParameterStoreBuildWrapper} in a running Jenkins.
 *
 * @author Rik Turnbull
 *
 */
@WithJenkins
class AwsParameterStoreBuildWrapperTest {

  private static final String ENDPOINT_PROPERTY = "aws.endpointUrlSsm";

  private JenkinsRule j;

  @BeforeEach
  void setUp(JenkinsRule rule) {
    j = rule;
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
  }

  /**
   * Test a pipeline using the real AWS client against a stub HTTP endpoint.
   */
  @Test
  void testPipeline() throws Exception {
    List<String> requests = new CopyOnWriteArrayList<>();
    HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> {
      requests.add(exchange.getRequestHeaders().getFirst("X-Amz-Target") + " " +
                   exchange.getRequestHeaders().getFirst("Authorization") + " " +
                   new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = "{\"Parameters\":[{\"Name\":\"/service/app/name1\",\"Value\":\"value1\"}]}".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/x-amz-json-1.1");
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    System.setProperty(ENDPOINT_PROPERTY, "http://127.0.0.1:" + server.getAddress().getPort());
    try {
      WorkflowJob job = j.createProject(WorkflowJob.class);
      job.setDefinition(new CpsFlowDefinition("""
        node {
          withEnv(['AWS_ACCESS_KEY_ID=test-key', 'AWS_SECRET_ACCESS_KEY=test-secret']) {
            withAWSParameterStore(credentialsId: '', naming: 'relative', path: '/service', recursive: true, regionName: 'eu-west-1') {
              stage('Test') {
                echo "APP_NAME1 is ${env.APP_NAME1}"
              }
            }
          }
        }
        """, true));

      j.assertLogContains("APP_NAME1 is value1", j.buildAndAssertSuccess(job));
    } finally {
      System.clearProperty(ENDPOINT_PROPERTY);
      server.stop(0);
    }

    assertEquals(1, requests.size());
    String request = requests.get(0);
    assertTrue(request.startsWith("AmazonSSM.GetParametersByPath "), request);
    assertTrue(request.contains("Credential=test-key/"), request);
    assertTrue(request.contains("/eu-west-1/ssm/"), request);
    assertTrue(request.contains("\"Recursive\":true"), request);
    assertTrue(request.contains("\"WithDecryption\":true"), request);
  }
}

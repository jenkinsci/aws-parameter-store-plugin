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

import hudson.EnvVars;
import hudson.model.TaskListener;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import jenkins.tasks.SimpleBuildWrapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.DescribeParametersRequest;
import software.amazon.awssdk.services.ssm.model.DescribeParametersResponse;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.GetParameterResponse;
import software.amazon.awssdk.services.ssm.model.GetParametersByPathRequest;
import software.amazon.awssdk.services.ssm.model.GetParametersByPathResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.ParameterMetadata;
import software.amazon.awssdk.services.ssm.model.SsmException;

/**
 * Parameterized tests for {@link AwsParameterStoreService}.
 *
 * @author Rik Turnbull
 *
 */
class AwsParameterStoreServiceTest {

  private static final int NAME = 0;
  private static final int VALUE = 1;

  private static final String CREDENTIALS_AWS_ADMIN = "aws-admin";
  private static final String CREDENTIALS_AWS_NO_DESCRIBE = "aws-no-describe";
  private static final String CREDENTIALS_AWS_NO_GET = "aws-no-get";
  private static final String CREDENTIALS_AWS_NO_GETBYPATH = "aws-no-getbypath";

  private static final String REGION_NAME = "eu-west-1";

  static Stream<Object[]> data() {
    return Arrays.stream(
      new Object[][] {
        { /* normal */
          new String[][] { { "name1", "value1" }, { "name2", "value2" } },
          null,
          false,
          "basename",
          "",
          new String[][] { { "NAME1", "value1" }, { "NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* non-alphanumerics */
          new String[][] { { "*X()_test", "value1" }, { "123abCD", "value2" }, { "name3","value3" } },
          null,
          false,
          "basename",
          "",
          new String[][] { { "_X___TEST", "value1" }, { "123ABCD", "value2" }, { "NAME3", "value3" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = null test */
          new String[][] { { "/service/name1", "value1" }, { "/service/name2", "value2" }, {"/ignore/name3", "value3"} },
          "/service/",
          true,
          null,
          "",
          new String[][] { { "NAME1", "value1" }, { "NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = basename test */
          new String[][] { { "/service/name1", "value1" }, { "/service/name2", "value2" }, {"/ignore/name3", "value3"} },
          "/service/",
          true,
          "basename",
          "",
          new String[][] { { "NAME1", "value1" }, { "NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = basename test - no trailing '/'*/
          new String[][] { { "/service/name1", "value1" }, { "/service/name2", "value2" }, {"/ignore/name3", "value3"} },
          "/service",
          true,
          "basename",
          "",
          new String[][] { { "NAME1", "value1" }, { "NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = absolute test */
          new String[][] { { "/service/name1", "value1" }, { "/service/name2", "value2" } },
          "/service/",
          true,
          "absolute",
          "",
          new String[][] { { "SERVICE_NAME1", "value1" }, { "SERVICE_NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = absolute test - no trailing '/' */
          new String[][] { { "/service/name1", "value1" }, { "/service/name2", "value2" } },
          "/service",
          true,
          "absolute",
          "",
          new String[][] { { "SERVICE_NAME1", "value1" }, { "SERVICE_NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = relative test */
          new String[][] { { "/service/app/name1", "value1" }, { "/service/name2", "value2" } },
          "/service/",
          true,
          "relative",
          "",
          new String[][] { { "APP_NAME1", "value1" }, { "NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* naming = relative test - no trailing '/' */
          new String[][] { { "/service/app/name1", "value1" }, { "/service/name2", "value2" } },
          "/service",
          true,
          "relative",
          "",
          new String[][] { { "APP_NAME1", "value1" }, { "NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes = single exact value */
          new String[][] { { "prefix1_name1", "value1" }, { "prefix2_name2", "value2" } },
          null,
          false,
          null,
          "prefix1_name1",
          new String[][] { { "PREFIX1_NAME1", "value1" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes = single prefix value */
          new String[][] { { "prefix1_name1", "value1" }, { "prefix2_name2", "value2" } },
          null,
          false,
          null,
          "prefix",
          new String[][] { { "PREFIX1_NAME1", "value1" }, { "PREFIX2_NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes = comma separated multi prefix value */
          new String[][] { { "prefix1_name1", "value1" }, { "prefix2_name2", "value2" } },
          null,
          false,
          null,
          "prefix1,prefix2_name2",
          new String[][] { { "PREFIX1_NAME1", "value1" }, { "PREFIX2_NAME2", "value2" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes with naming = basename */
          new String[][] { { "/service/app/name1", "value1" }, { "/service/name2", "value2" }, { "/ignore/name3", "value3" } },
          null,
          false,
          "basename",
          "/service/app/name1,/service/name2",
          new String[][] { { "NAME1", "value1" }, { "NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes with naming = absolute */
          new String[][] { { "/service/app/name1", "value1" }, { "/service/name2", "value2" }, { "/ignore/name3", "value3" } },
          null,
          false,
          "absolute",
          "/service/app/name1,/service/name2",
          new String[][] { { "SERVICE_APP_NAME1", "value1" }, { "SERVICE_NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes with naming = relative, which needs a path */
          new String[][] { { "/service/app/name1", "value1" }, { "/service/name2", "value2" }, { "/ignore/name3", "value3" } },
          null,
          false,
          "relative",
          "/service/app/name1,/service/name2",
          new String[][] { { "SERVICE_APP_NAME1", "value1" }, { "SERVICE_NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* namePrefixes with naming = null */
          new String[][] { { "/service/app/name1", "value1" }, { "/service/name2", "value2" }, { "/ignore/name3", "value3" } },
          null,
          false,
          null,
          "/service/app/name1,/service/name2",
          new String[][] { { "SERVICE_APP_NAME1", "value1" }, { "SERVICE_NAME2", "value2" }, { "NAME3", null } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* empty values */
          new String[][] { { "name1", "" }, { "name2", null }, { "name3","value3" } },
          null,
          false,
          "basename",
          "",
          new String[][] { { "NAME1", "" }, { "NAME2", null }, { "NAME3", "value3" } },
          CREDENTIALS_AWS_ADMIN
        },
        { /* no describe */
          new String[][] { { "name1", "value1" }, { "name2", "value2" } },
          null,
          false,
          "basename",
          "",
          new String[][] { { "NAME1", null }, { "NAME2", null } },
          CREDENTIALS_AWS_NO_DESCRIBE
        },
        { /* no get-parameter */
          new String[][] { { "name1", "value1" }, { "name2", "value2" } },
          null,
          false,
          "basename",
          "",
          new String[][] { { "NAME1", null }, { "NAME2", "value2" } },
          CREDENTIALS_AWS_NO_GET
        },
        { /* no get-parameter-by-path */
          new String[][] { { "name1", "value1" }, { "name2", "value2" } },
          "/service/",
          true,
          "basename",
          "",
          new String[][] { { "NAME1", null }, { "NAME2", null } },
          CREDENTIALS_AWS_NO_GETBYPATH
        }
      }
    );
  }

  /**
   * Tests that parameters are added to the environment with the expected names.
   */
  @ParameterizedTest
  @MethodSource("data")
  void testBuildEnvVars(String[][] parameters, String path, Boolean recursive, String naming, String namePrefixes, String[][] expected, String credentialsId) throws Exception {
    SimpleBuildWrapper.Context context = new SimpleBuildWrapper.Context();
    FakeSsmClient client = new FakeSsmClient(parameters, credentialsId);
    AwsParameterStoreService awsParameterStoreService = new AwsParameterStoreService(credentialsId, REGION_NAME, null, TaskListener.NULL, false) {
      @Override
      SsmClient createClient(Map<String,String> env) {
        return client;
      }
    };

    awsParameterStoreService.buildEnvVars(context, new EnvVars(), path, recursive, naming, namePrefixes);

    for(String[] variable : expected) {
      assertEquals(variable[VALUE], context.getEnv().get(variable[NAME]), variable[NAME]);
    }
    assertTrue(client.closed, "client closed");
  }

  @Test
  void testBlankEnvironmentCredentialsAreIgnored() {
    assertNull(AwsParameterStoreService.getEnvironmentCredentialsProvider(Map.of()));
    assertNull(AwsParameterStoreService.getEnvironmentCredentialsProvider(
      Map.of("AWS_ACCESS_KEY_ID", "", "AWS_SECRET_ACCESS_KEY", "")));
    assertNull(AwsParameterStoreService.getEnvironmentCredentialsProvider(
      Map.of("AWS_ACCESS_KEY_ID", "key", "AWS_SECRET_ACCESS_KEY", " ")));
  }

  @Test
  void testEnvironmentCredentials() {
    AwsCredentials basic = AwsParameterStoreService.getEnvironmentCredentialsProvider(
      Map.of("AWS_ACCESS_KEY_ID", "key", "AWS_SECRET_ACCESS_KEY", "secret", "AWS_SESSION_TOKEN", "")).resolveCredentials();
    assertEquals(AwsBasicCredentials.create("key", "secret"), basic);

    AwsCredentials session = AwsParameterStoreService.getEnvironmentCredentialsProvider(
      Map.of("AWS_ACCESS_KEY_ID", "key", "AWS_SECRET_ACCESS_KEY", "secret", "AWS_SESSION_TOKEN", "token")).resolveCredentials();
    assertEquals(AwsSessionCredentials.create("key", "secret", "token"), session);
  }

  /**
   * In-memory parameter store which returns one parameter per page, so that paging is always exercised.
   */
  private static class FakeSsmClient implements SsmClient {
    private final String[][] parameters;
    private final String credentialsId;
    private boolean closed;

    FakeSsmClient(String[][] parameters, String credentialsId) {
      this.parameters = parameters;
      this.credentialsId = credentialsId;
    }

    @Override
    public DescribeParametersResponse describeParameters(DescribeParametersRequest request) {
      denyIf(CREDENTIALS_AWS_NO_DESCRIBE);
      List<String[]> matches = new ArrayList<>();
      for(String[] parameter : parameters) {
        if(!request.hasParameterFilters() ||
            request.parameterFilters().get(0).values().stream().anyMatch(parameter[NAME]::startsWith)) {
          matches.add(parameter);
        }
      }
      int page = page(request.nextToken());
      return DescribeParametersResponse.builder().
               parameters(ParameterMetadata.builder().name(matches.get(page)[NAME]).build()).
               nextToken(nextToken(page, matches)).
               build();
    }

    @Override
    public GetParameterResponse getParameter(GetParameterRequest request) {
      assertTrue(request.withDecryption(), "withDecryption");
      if(request.name().equals(parameters[0][NAME])) {
        denyIf(CREDENTIALS_AWS_NO_GET);
      }
      for(String[] parameter : parameters) {
        if(parameter[NAME].equals(request.name())) {
          return GetParameterResponse.builder().parameter(toParameter(parameter)).build();
        }
      }
      throw SsmException.builder().message("ParameterNotFound").build();
    }

    @Override
    public GetParametersByPathResponse getParametersByPath(GetParametersByPathRequest request) {
      denyIf(CREDENTIALS_AWS_NO_GETBYPATH);
      assertTrue(request.withDecryption(), "withDecryption");
      List<String[]> matches = new ArrayList<>();
      for(String[] parameter : parameters) {
        if(parameter[NAME].startsWith(request.path())) {
          matches.add(parameter);
        }
      }
      int page = page(request.nextToken());
      return GetParametersByPathResponse.builder().
               parameters(toParameter(matches.get(page))).
               nextToken(nextToken(page, matches)).
               build();
    }

    @Override
    public String serviceName() {
      return SERVICE_NAME;
    }

    @Override
    public void close() {
      closed = true;
    }

    private void denyIf(String deniedCredentialsId) {
      if(deniedCredentialsId.equals(credentialsId)) {
        throw SsmException.builder().message("AccessDenied").build();
      }
    }

    private static int page(String token) {
      return token == null ? 0 : Integer.parseInt(token);
    }

    private static String nextToken(int page, List<String[]> matches) {
      return page + 1 < matches.size() ? String.valueOf(page + 1) : null;
    }

    private static Parameter toParameter(String[] parameter) {
      return Parameter.builder().name(parameter[NAME]).value(parameter[VALUE]).build();
    }
  }
}

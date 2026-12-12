/**
  * MIT License
  *
  * Copyright (c) 2018 Rik Turnbull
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

import com.cloudbees.jenkins.plugins.awscredentials.AWSCredentialsHelper;
import com.cloudbees.jenkins.plugins.awscredentials.AmazonWebServicesCredentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;

import hudson.AbortException;
import hudson.ProxyConfiguration;
import hudson.Util;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.util.Secret;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import jenkins.model.Jenkins;
import jenkins.tasks.SimpleBuildWrapper;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.SsmClientBuilder;
import software.amazon.awssdk.services.ssm.model.DescribeParametersRequest;
import software.amazon.awssdk.services.ssm.model.DescribeParametersResponse;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.GetParametersByPathRequest;
import software.amazon.awssdk.services.ssm.model.GetParametersByPathResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.ParameterMetadata;
import software.amazon.awssdk.services.ssm.model.ParameterStringFilter;
import software.amazon.awssdk.services.ssm.model.ParameterType;

/**
 * AWS Parameter Store client.
 *
 * @author Rik Turnbull
 *
 */
public class AwsParameterStoreService {
  public static final String DEFAULT_REGION = "us-east-1";
  public static final String NAMING_BASENAME = "basename";
  public static final String NAMING_RELATIVE = "relative";
  public static final String NAMING_ABSOLUTE = "absolute";

  private static final String AWS_ACCESS_KEY_ID = "AWS_ACCESS_KEY_ID";
  private static final String AWS_SECRET_ACCESS_KEY = "AWS_SECRET_ACCESS_KEY";
  private static final String AWS_SESSION_TOKEN = "AWS_SESSION_TOKEN";

  private static final Logger LOGGER = Logger.getLogger(AwsParameterStoreService.class.getName());

  private final String credentialsId;
  private final String regionName;

  private final Run<?, ?> run;
  private final TaskListener listener;
  private final boolean failOnError;

  private final List<String> secrets = new ArrayList<>();
  private boolean parametersFound;
  private boolean problemReported;

  /**
   * Creates a new {@link AwsParameterStoreService}.
   *
   * @param credentialsId  AWS credentials identifier
   * @param regionName     AWS region name
   * @param run            build which uses the credentials
   * @param listener       where to report problems
   * @param failOnError    whether problems fail the build
   */
  public AwsParameterStoreService(String credentialsId, String regionName, Run<?, ?> run, TaskListener listener, boolean failOnError) {
    this.credentialsId = credentialsId;
    final String region = Util.fixEmptyAndTrim(regionName);
    this.regionName = region == null ? DEFAULT_REGION : region;
    this.run = run;
    this.listener = listener;
    this.failOnError = failOnError;
  }

  /**
   * Creates an {@link SsmClient} using the <code>credentialsId</code> and <code>regionName</code>.
   * The caller must close it.
   *
   * @param env execution environment variables
   * @return a new {@link SsmClient}
   * @throws AbortException if the credentials are not found and <code>failOnError</code> is set
   */
  SsmClient createClient(Map<String,String> env) throws AbortException {
    final ApacheHttpClient.Builder httpClientBuilder = ApacheHttpClient.builder();
    final ProxyConfiguration proxy = Jenkins.get().getProxy();
    if(proxy != null && Util.fixEmptyAndTrim(proxy.name) != null) {
      httpClientBuilder.proxyConfiguration(
        software.amazon.awssdk.http.apache.ProxyConfiguration.builder().
          endpoint(URI.create("http://" + proxy.name + ":" + proxy.port)).
          username(proxy.getUserName()).
          password(Secret.toString(proxy.getSecretPassword())).
          build());
    }

    final SsmClientBuilder clientBuilder = SsmClient.builder().
                                             httpClientBuilder(httpClientBuilder).
                                             region(Region.of(regionName));

    // try and use either credentials provider from Jenkins or environment variables
    // otherwise fallback to default AWS credential chain from Jenkins controller
    final AwsCredentialsProvider credentialsProvider = getAwsCredentialsProvider(env);
    if(credentialsProvider != null) {
      clientBuilder.credentialsProvider(credentialsProvider);
    }
    return clientBuilder.build();
  }

  /**
   * Gets AWS credentials provider. If a Jenkins credentialsId is supplied, use
   * inbuilt Jenkins provider, if AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY are
   * set then use static credentials provider, otherwise return none.
   *
   * @param env execution environment variables
   * @return AWS credentials provider for <code>credentialsId</code> or from
   * environment
   * @throws AbortException if the credentials are not found and <code>failOnError</code> is set
   */
  private AwsCredentialsProvider getAwsCredentialsProvider(Map<String,String> env) throws AbortException {
    if(Util.fixEmpty(credentialsId) != null) {
      AmazonWebServicesCredentials credentials =
        CredentialsProvider.findCredentialById(credentialsId, AmazonWebServicesCredentials.class, run);
      if(credentials == null) {
        // earlier versions only looked here, which also finds credentials with system scope
        credentials = AWSCredentialsHelper.getCredentials(credentialsId, Jenkins.get());
      }
      if(credentials == null) {
        report("Credentials \"" + credentialsId + "\" not found, using the default credentials provider chain", null);
      }
      return credentials;
    }

    return getEnvironmentCredentialsProvider(env);
  }

  /**
   * Gets AWS credentials provider from environment variables. Blank variables are treated as not set.
   *
   * @param env execution environment variables
   * @return AWS credentials provider, or <code>null</code> if the access key is not set
   */
  static AwsCredentialsProvider getEnvironmentCredentialsProvider(Map<String,String> env) {
    final String accessKeyId = Util.fixEmptyAndTrim(env.get(AWS_ACCESS_KEY_ID));
    final String secretAccessKey = Util.fixEmptyAndTrim(env.get(AWS_SECRET_ACCESS_KEY));
    if(accessKeyId == null || secretAccessKey == null) {
      return null;
    }

    final String sessionToken = Util.fixEmptyAndTrim(env.get(AWS_SESSION_TOKEN));
    return StaticCredentialsProvider.create(
      sessionToken == null
        ? AwsBasicCredentials.create(accessKeyId, secretAccessKey)
        : AwsSessionCredentials.create(accessKeyId, secretAccessKey, sessionToken));
  }

  /**
   * Adds environment variables to <code>context</code>.
   *
   * @param context       SimpleBuildWrapper context
   * @param env           execution environment variables
   * @param path          hierarchy for the parameter
   * @param recursive     fetch all parameters within a hierarchy
   * @param naming        environment variable naming: basename, relative, absolute
   * @param namePrefixes  filter parameters by Name with beginsWith filter
   * @throws AbortException if there is a problem and <code>failOnError</code> is set
   */
  public void buildEnvVars(SimpleBuildWrapper.Context context, Map<String,String> env, String path, Boolean recursive, String naming, String namePrefixes) throws AbortException {
    try(SsmClient client = createClient(env)) {
      if(Util.fixEmpty(path) == null) {
        buildEnvVarsWithParameters(context, client, naming, namePrefixes);
      } else {
        buildEnvVarsWithParametersByPath(context, client, path, recursive, naming);
      }
    }
    if(!parametersFound && !problemReported) {
      report("No parameters found in region " + regionName, null);
    }
  }

  /**
   * Adds environment variables to <code>context</code> using <code>describeParameters</code>.
   *
   * @param context       SimpleBuildWrapper context
   * @param client        AWS Systems Manager client
   * @param naming        environment variable naming: basename, relative, absolute
   * @param namePrefixes  filter parameters by Name with beginsWith filter
   */
  private void buildEnvVarsWithParameters(SimpleBuildWrapper.Context context, SsmClient client, String naming, String namePrefixes) throws AbortException {
    final List<String> names = new ArrayList<>();

    try {
      final DescribeParametersRequest.Builder describeParametersRequest = DescribeParametersRequest.builder().maxResults(50);
      if(Util.fixEmpty(namePrefixes) != null) {
        describeParametersRequest.parameterFilters(
          ParameterStringFilter.builder().key("Name").option("BeginsWith").values(namePrefixes.split(",")).build());
      }
      for(DescribeParametersResponse page : client.describeParametersPaginator(describeParametersRequest.build())) {
        for(ParameterMetadata metadata : page.parameters()) {
          names.add(metadata.name());
        }
      }
    } catch(RuntimeException e) {
      report("Cannot fetch parameters", e);
    }

    for(String name : names) {
      try {
        final GetParameterRequest getParameterRequest = GetParameterRequest.builder().name(name).withDecryption(true).build();
        addParameter(context, toEnvironmentVariable(name, null, naming), client.getParameter(getParameterRequest).parameter());
      } catch(RuntimeException e) {
        report("Cannot fetch parameter \"" + name + "\"", e);
      }
    }
  }

  /**
   * Adds environment variables to <code>context</code> using <code>getParametersByPath</code>.
   *
   * @param context       SimpleBuildWrapper context
   * @param client        AWS Systems Manager client
   * @param path          hierarchy for the parameter
   * @param recursive     fetch all parameters within a hierarchy
   * @param naming        environment variable naming: basename, relative, absolute
   */
  private void buildEnvVarsWithParametersByPath(SimpleBuildWrapper.Context context, SsmClient client, String path, Boolean recursive, String naming) throws AbortException {
    try {
      final GetParametersByPathRequest getParametersByPathRequest =
         GetParametersByPathRequest.builder().path(path).
                                              recursive(recursive).
                                              withDecryption(true).
                                              build();
      for(GetParametersByPathResponse page : client.getParametersByPathPaginator(getParametersByPathRequest)) {
        for(Parameter parameter : page.parameters()) {
          try {
            addParameter(context, toEnvironmentVariable(parameter.name(), path, naming), parameter);
          } catch(RuntimeException e) {
            report("Cannot add parameter \"" + parameter.name() + "\" to environment", e);
          }
        }
      }
    } catch(RuntimeException e) {
      report("Cannot fetch parameters by path \"" + path + "\"", e);
    }
  }

  private void addParameter(SimpleBuildWrapper.Context context, String environmentVariable, Parameter parameter) {
    parametersFound = true;
    if(parameter.type() == ParameterType.SECURE_STRING && parameter.value() != null) {
      secrets.add(parameter.value());
    }
    context.env(environmentVariable, parameter.value());
  }

  /**
   * Reports a problem in the build log, or fails the build if <code>failOnError</code> is set.
   *
   * @param problem  description of the problem
   * @param cause    cause of the problem, or <code>null</code>
   * @throws AbortException if <code>failOnError</code> is set
   */
  private void report(String problem, RuntimeException cause) throws AbortException {
    problemReported = true;
    LOGGER.log(Level.WARNING, problem, cause);
    final String message = "AWS Parameter Store: " + problem + (cause == null ? "" : ": " + cause.getMessage());
    if(failOnError) {
      throw new AbortException(message);
    }
    listener.getLogger().println("WARNING: " + message);
  }

  /**
   * Gets the decrypted values of the <code>SecureString</code> parameters which have been fetched.
   *
   * @return values which must not appear in the build log
   */
  List<String> getSecrets() {
    return Collections.unmodifiableList(secrets);
  }

  /**
   * Converts <code>name</code> to uppercase. All non alphanumeric characters are converted to underscores.
   * If <code>naming</code> is <code>basename</code> then the environment variable name is anything after the
   * last '/' in the parameter name, if it is <code>relative</code> then the environment variable name is
   * anything after the <code>path</code>, otherwise the full path is used. The default is <code>basename</code>
   * when there is a <code>path</code>, and the full path when there is not.
   *
   * @param name    parameter name
   * @param path    hierarchy for the parameter, or <code>null</code>
   * @param naming  environment variable naming: basename, relative, absolute
   */
  private String toEnvironmentVariable(String name, String path, String naming) {
    StringBuilder environmentVariable = new StringBuilder();
    int start = 0;
    if(NAMING_RELATIVE.equals(naming)) {
      if(path != null && name.length() > path.length()) {
        start = path.length();
      }
    } else if(NAMING_BASENAME.equals(naming) || (path != null && !NAMING_ABSOLUTE.equals(naming))) {
      start = name.lastIndexOf('/')+1;
    }
    if(name.charAt(start) == '/') {
      start++;
    }
    for(int i = start; i < name.length(); i++) {
      char c = name.charAt(i);
      if(Character.isLetter(c)) {
        environmentVariable.append(Character.toUpperCase(c));
      } else if(Character.isDigit(c)) {
        environmentVariable.append(c);
      } else {
        environmentVariable.append('_');
      }
    }
    return environmentVariable.toString();
  }
}

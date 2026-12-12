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

import com.cloudbees.jenkins.plugins.awscredentials.AmazonWebServicesCredentials;
import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;

import edu.umd.cs.findbugs.annotations.NonNull;

import hudson.EnvVars;
import hudson.Extension;
import hudson.FilePath;
import hudson.Launcher;
import hudson.Util;
import hudson.console.ConsoleLogFilter;
import hudson.model.AbstractProject;
import hudson.model.Item;
import hudson.model.Queue;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.model.queue.Tasks;
import hudson.security.ACL;
import hudson.tasks.BuildWrapperDescriptor;
import hudson.util.ListBoxModel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import jenkins.model.Jenkins;
import jenkins.tasks.SimpleBuildWrapper;

import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;

import org.jenkinsci.Symbol;

import software.amazon.awssdk.regions.Region;

/**
 * A Jenkins {@link hudson.tasks.BuildWrapper} for AWS Parameter Store.
 *
 * @author Rik Turnbull
 *
 */
public class AwsParameterStoreBuildWrapper extends SimpleBuildWrapper {

  private String credentialsId;
  private String regionName;
  private String path;
  private Boolean recursive;
  private String naming;
  private String namePrefixes;
  private boolean failOnError;

  /** Log filters by build, because concurrent builds of a freestyle job share this object. */
  private transient Map<Run<?, ?>, SecretMaskingFilter> filters;

  /**
   * Creates a new {@link AwsParameterStoreBuildWrapper}.
   */
  @DataBoundConstructor
  public AwsParameterStoreBuildWrapper() {
    this(null, null, null, false, null, null);
  }

  /**
   * Creates a new {@link AwsParameterStoreBuildWrapper}.
   *
   * @param credentialsId   aws credentials id
   * @param regionName      aws region name
   * @param path            hierarchy for the parameter
   * @param recursive       fetch all parameters within a hierarchy
   * @param naming          environment variable naming: basename, absolute, relative
   * @param namePrefixes    filter parameters by Name with beginsWith filter
   */
  @Deprecated
  public AwsParameterStoreBuildWrapper(String credentialsId, String regionName, String path, Boolean recursive, String naming, String namePrefixes) {
    this.credentialsId = credentialsId;
    this.regionName = regionName;
    this.path = path;
    this.recursive = recursive;
    this.naming = naming;
    this.namePrefixes = namePrefixes;
  }

  /**
   * Gets AWS credentials identifier.
   * @return AWS credentials identifier
   */
  public String getCredentialsId() {
    return credentialsId;
  }

  /**
   * Sets the AWS credentials identifier.
   *
   * @param credentialsId  aws credentials id
   */
  @DataBoundSetter
  public void setCredentialsId(String credentialsId) {
    this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
  }

  /**
   * Gets AWS region name.
   * @return aws region name
   */
  public String getRegionName() {
      return regionName;
  }

  /**
   * Sets the AWS region name.
   *
   * @param regionName  aws region name
   */
  @DataBoundSetter
  public void setRegionName(String regionName) {
    this.regionName = regionName;
  }

  /**
   * Gets path.
   * @return path
   */
  public String getPath() {
      return path;
  }

  /**
   * Sets the AWS Parameter Store hierarchy.
   *
   * @param path  aws parameter store hierarchy
   */
  @DataBoundSetter
  public void setPath(String path) {
    this.path = Util.fixEmptyAndTrim(path);
  }

  /**
   * Gets recursive flag.
   * @return recursive
   */
  public Boolean getRecursive() {
     return recursive;
   }

   /**
    * Sets the recursive flag.
    *
    * @param recursive  recursive flag
    */
   @DataBoundSetter
   public void setRecursive(Boolean recursive) {
     this.recursive = recursive;
   }

  /**
   * Gets naming: basename, absolute, relative.
   * @return naming.
   */
  public String getNaming() {
    return naming;
  }

  /**
   * Sets the naming type: basename, absolute, relative.
   *
   * @param naming  the naming type
   */
  @DataBoundSetter
  public void setNaming(String naming) {
    this.naming = naming;
  }

  /**
   * Gets namePrefixes (comma separated)
   * @return namePrefixes.
   */
  public String getNamePrefixes() {
    return namePrefixes;
  }

  /**
   * Sets the name prefixes filter.
   *
   * @param namePrefixes  name prefixes filter
   */
  @DataBoundSetter
  public void setNamePrefixes(String namePrefixes) {
    this.namePrefixes = Util.fixEmptyAndTrim(namePrefixes);
  }

  /**
   * Gets fail on error flag.
   * @return whether a problem fetching parameters fails the build
   */
  public boolean isFailOnError() {
    return failOnError;
  }

  /**
   * Sets the fail on error flag.
   *
   * @param failOnError  whether a problem fetching parameters fails the build
   */
  @DataBoundSetter
  public void setFailOnError(boolean failOnError) {
    this.failOnError = failOnError;
  }

  @Override
  public void setUp(Context context, Run<?, ?> run, FilePath workspace, Launcher launcher, TaskListener listener, EnvVars initialEnvironment) throws IOException, InterruptedException {
    AwsParameterStoreService awsParameterStoreService = new AwsParameterStoreService(credentialsId, regionName, run, listener, failOnError);
    try {
      awsParameterStoreService.buildEnvVars(context, initialEnvironment, path, recursive, naming, namePrefixes);
    } finally {
      getFilter(run).setSecrets(awsParameterStoreService.getSecrets());
    }
  }

  /**
   * Masks <code>SecureString</code> values. Called before {@link #setUp} in a freestyle build and after it in a pipeline.
   */
  @Override
  public ConsoleLogFilter createLoggerDecorator(@NonNull Run<?, ?> build) {
    return getFilter(build);
  }

  private synchronized SecretMaskingFilter getFilter(Run<?, ?> run) {
    if(filters == null) {
      filters = new WeakHashMap<>();
    }
    return filters.computeIfAbsent(run, r -> new SecretMaskingFilter(r.getCharset().name()));
  }

  /**
   * A Jenkins <code>BuildWrapperDescriptor</code> for the {@link AwsParameterStoreBuildWrapper}.
   *
   * @author Rik Turnbull
   *
   */
  @Extension @Symbol("withAWSParameterStore")
  public static final class DescriptorImpl extends BuildWrapperDescriptor  {
    @Override
    public String getDisplayName() {
      return Messages.displayName();
    }

    /**
     * Returns a list of the AWS credentials identifiers which are available to a job.
     * @param item           the job, or <code>null</code> if there is none
     * @param credentialsId  the current value
     * @return {@link ListBoxModel} populated with AWS credential identifiers
     */
    public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item, @QueryParameter String credentialsId) {
      final StandardListBoxModel result = new StandardListBoxModel();
      if(item == null
          ? !Jenkins.get().hasPermission(Jenkins.ADMINISTER)
          : !item.hasPermission(Item.EXTENDED_READ) && !item.hasPermission(CredentialsProvider.USE_ITEM)) {
        return result.includeCurrentValue(credentialsId);
      }
      return result.
               includeEmptyValue().
               includeMatchingAs(
                 item instanceof Queue.Task ? Tasks.getAuthenticationOf2((Queue.Task)item) : ACL.SYSTEM2,
                 item,
                 AmazonWebServicesCredentials.class,
                 Collections.emptyList(),
                 CredentialsMatchers.always()).
               includeCurrentValue(credentialsId);
    }

    /**
     * Returns a list of AWS region names.
     * @return {@link ListBoxModel} populated with AWS region names
     */
    public ListBoxModel doFillRegionNameItems() {
      final ListBoxModel options = new ListBoxModel();
      final List<String> regionNames = new ArrayList<>();
      for(Region region : Region.regions()) {
        // skip pseudo regions such as "aws-global", which have no SSM endpoint
        if(!region.isGlobalRegion()) {
          regionNames.add(region.id());
        }
      }
      Collections.sort(regionNames);
      options.add("- select -", "");
      for(String regionName : regionNames) {
        options.add(regionName);
      }
      return options;
    }

    /**
     * Returns a list of naming options: basename, absolute, relative.
     * @return {@link ListBoxModel} populated with AWS region names
     */
    public ListBoxModel doFillNamingItems() {
      final ListBoxModel options = new ListBoxModel();
      options.add("- select -", "");
      options.add(AwsParameterStoreService.NAMING_BASENAME);
      options.add(AwsParameterStoreService.NAMING_RELATIVE);
      options.add(AwsParameterStoreService.NAMING_ABSOLUTE);
      return options;
    }

    @Override
    public boolean isApplicable(AbstractProject<?, ?> item) {
      return true;
    }
  }
}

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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cloudbees.jenkins.plugins.awscredentials.AWSCredentialsImpl;
import com.cloudbees.hudson.plugins.folder.Folder;
import com.cloudbees.hudson.plugins.folder.properties.FolderCredentialsProvider.FolderCredentialsProperty;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.domains.Domain;
import com.cloudbees.plugins.credentials.domains.DomainCredentials;

import hudson.model.FreeStyleProject;
import hudson.model.Item;
import hudson.model.User;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.ListBoxModel;

import java.util.List;
import java.util.Set;

import jenkins.model.Jenkins;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Tests for {@link AwsParameterStoreBuildWrapper.DescriptorImpl}.
 *
 * @author Rik Turnbull
 *
 */
@WithJenkins
class AwsParameterStoreBuildWrapperDescriptorTest {

  private JenkinsRule j;
  private AwsParameterStoreBuildWrapper.DescriptorImpl descriptor;

  @BeforeEach
  void setUp(JenkinsRule rule) {
    j = rule;
    descriptor = j.jenkins.getDescriptorByType(AwsParameterStoreBuildWrapper.DescriptorImpl.class);
  }

  @Test
  void testDoFillCredentialsIdItems() throws Exception {
    SystemCredentialsProvider.getInstance().getCredentials().add(
      new AWSCredentialsImpl(CredentialsScope.GLOBAL, "global", "key", "secret", "description"));
    Folder folder = j.createProject(Folder.class);
    folder.addProperty(new FolderCredentialsProperty(new DomainCredentials[] {
      new DomainCredentials(Domain.global(), List.of(
        new AWSCredentialsImpl(CredentialsScope.GLOBAL, "folder", "key", "secret", "description")))
    }));
    FreeStyleProject project = folder.createProject(FreeStyleProject.class, "job");

    assertEquals(List.of("", "global"), values(descriptor.doFillCredentialsIdItems(null, "")));
    assertEquals(Set.of("", "global", "folder"), Set.copyOf(values(descriptor.doFillCredentialsIdItems(project, ""))));
  }

  @Test
  void testDoFillCredentialsIdItemsNeedsPermission() throws Exception {
    SystemCredentialsProvider.getInstance().getCredentials().add(
      new AWSCredentialsImpl(CredentialsScope.GLOBAL, "global", "key", "secret", "description"));
    FreeStyleProject project = j.createFreeStyleProject();
    j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
    j.jenkins.setAuthorizationStrategy(new MockAuthorizationStrategy().
      grant(Jenkins.READ, Item.READ).everywhere().to("reader").
      grant(Jenkins.READ, Item.READ, Item.CONFIGURE).everywhere().to("developer"));

    try(ACLContext ignored = ACL.as2(User.getById("reader", true).impersonate2())) {
      assertEquals(List.of("current"), values(descriptor.doFillCredentialsIdItems(project, "current")));
      assertEquals(List.of("current"), values(descriptor.doFillCredentialsIdItems(null, "current")));
    }
    try(ACLContext ignored = ACL.as2(User.getById("developer", true).impersonate2())) {
      assertTrue(values(descriptor.doFillCredentialsIdItems(project, "")).contains("global"));
    }
  }

  @Test
  void testDoFillRegionNameItems() {
    List<String> regionNames = values(descriptor.doFillRegionNameItems());
    assertTrue(regionNames.contains("us-east-1"));
    assertTrue(regionNames.contains("eu-west-1"));
    assertFalse(regionNames.contains("aws-global"));
  }

  @Test
  void testDoFillNamingItems() {
    assertEquals(4, descriptor.doFillNamingItems().size());
  }

  @Test
  void testGetDisplayName() {
    assertEquals("With AWS Parameter Store", descriptor.getDisplayName());
  }

  @Test
  void testIsApplicable() {
    assertTrue(descriptor.isApplicable(null));
  }

  private static List<String> values(ListBoxModel items) {
    return items.stream().map(item -> item.value).toList();
  }
}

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

import hudson.console.ConsoleLogFilter;
import hudson.model.Run;
import hudson.util.Secret;

import java.io.OutputStream;
import java.io.Serializable;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.jenkinsci.plugins.credentialsbinding.masking.SecretPatterns;

/**
 * Masks secret parameter values in the build log.
 * <p>
 * Freestyle builds decorate the log before any parameters are fetched, so the secrets can be supplied later.
 * Pipeline builds save the filter with the build, and may send it to an agent, so it is serializable.
 *
 * @author Rik Turnbull
 *
 */
class SecretMaskingFilter extends ConsoleLogFilter implements Serializable {

  private static final long serialVersionUID = 1L;

  /** Shorter lines of a multi-line secret, such as a closing bracket, are too common to mask. */
  private static final int MINIMUM_LINE_LENGTH = 8;

  private final String charsetName;

  private volatile Secret pattern;

  /**
   * Creates a new {@link SecretMaskingFilter} which masks nothing until {@link #setSecrets} is called.
   *
   * @param charsetName  character set of the build log
   */
  SecretMaskingFilter(String charsetName) {
    this.charsetName = charsetName;
  }

  /**
   * Sets the values to mask. The log is masked a line at a time, so the lines of a multi-line value are also
   * masked individually.
   *
   * @param secrets  values to mask
   */
  void setSecrets(Collection<String> secrets) {
    final Set<String> values = new LinkedHashSet<>(secrets);
    for(String secret : secrets) {
      // often stored with a trailing newline which is removed before use
      values.add(secret.strip());
      secret.lines().map(String::strip).filter(line -> line.length() >= MINIMUM_LINE_LENGTH).forEach(values::add);
    }
    if(!values.isEmpty()) {
      pattern = Secret.fromString(SecretPatterns.getAggregateSecretPattern(values).pattern());
    }
  }

  @Override
  public OutputStream decorateLogger(Run build, OutputStream logger) {
    return new SecretPatterns.MaskingOutputStream(logger, this::compile, charsetName);
  }

  private Pattern compile() {
    final Secret current = pattern;
    return current == null ? null : Pattern.compile(current.getPlainText());
  }
}

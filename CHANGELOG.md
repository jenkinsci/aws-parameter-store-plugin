## 2.0.0 (unreleased)

  * Require Jenkins 2.568.3 and Java 21
  * Migrate to AWS SDK for Java 2.x
  * Remove use of Commons Lang 2, which was removed from Jenkins 2.579
  * Mask `SecureString` values in the build log ([#12](https://github.com/jenkinsci/aws-parameter-store-plugin/issues/12))
  * Report problems fetching parameters in the build log, and add `failOnError` to fail the build instead ([#9](https://github.com/jenkinsci/aws-parameter-store-plugin/issues/9))
  * Use credentials from the folder of the job, in preference to global credentials with the same id ([#9](https://github.com/jenkinsci/aws-parameter-store-plugin/issues/9))
  * **Breaking:** `naming: 'basename'` is no longer ignored when there is no `path`, for example when using `namePrefixes` ([#14](https://github.com/jenkinsci/aws-parameter-store-plugin/issues/14)). To keep the previous environment variable names use `naming: 'absolute'`

## 1.2.2 (2020-01-05)

  * Use HTTPS URLs in pom (@daniel-beck)
  * Added support for AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY (@callum-p)

## 1.2.1 (2018-11-04)

  * Added empty constructor to better support declaritive pipelines.

## 1.2.0 (2018-09-30)

  * Merged in support for name prefixes (thanks [@soloman1124](https://github.com/soloman1124/))
  * Added help hints

## 1.1.0 (2018-04-05)

  * Add support for pipelines
  * Add naming options for environment variables: basename, absolute, relative
  * Migrate deprecated AWS API calls

## 1.0.0 (2018-03-27)

  * Initial release

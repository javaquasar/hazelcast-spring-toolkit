package io.github.javaquasar.hazelcast.toolkit.boot4.issue;

import io.github.javaquasar.hazelcast.toolkit.spring.test.l2issue.SharedIssueUser;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;

@SpringBootApplication
@EntityScan(basePackageClasses = SharedIssueUser.class)
public class Boot4IssueTestApplication {
}

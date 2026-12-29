package sample.books;

import com.hazelcast.core.HazelcastInstance;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration(proxyBeanMethods = false)
public class BookLookupConfiguration {
    @Bean(destroyMethod = "shutdown")
    ThreadPoolExecutor bookSubmissions() {
        return BoundedBookRead.newExecutor(2, 8);
    }

    @Bean
    BoundedBookRead bookLookup(@Qualifier("booksClient") HazelcastInstance client,
                               @Qualifier("bookSubmissions") ThreadPoolExecutor submissions) {
        return new BoundedBookRead(client, submissions, 8);
    }
}

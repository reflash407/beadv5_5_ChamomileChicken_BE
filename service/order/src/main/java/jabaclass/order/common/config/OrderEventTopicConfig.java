package jabaclass.order.common.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class OrderEventTopicConfig {

	@Bean
	public NewTopic orderEvents() {
		return TopicBuilder.name("order.events").partitions(3).replicas(1).build();
	}
}

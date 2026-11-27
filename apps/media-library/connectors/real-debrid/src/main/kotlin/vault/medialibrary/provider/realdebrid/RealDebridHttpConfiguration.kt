package vault.medialibrary.provider.realdebrid

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer

@Configuration(proxyBeanMethods = false)
class RealDebridHttpConfiguration {
    @Bean
    fun realDebridHttpGroup(pacing: RealDebridRequestPacing): RestClientHttpServiceGroupConfigurer =
        RestClientHttpServiceGroupConfigurer { groups ->
            groups.filterByName("realdebrid").forEachClient { _, builder -> builder.requestInterceptor(pacing) }
        }
}

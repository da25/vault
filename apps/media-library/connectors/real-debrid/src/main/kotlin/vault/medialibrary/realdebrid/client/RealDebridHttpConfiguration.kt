package vault.medialibrary.realdebrid.client

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer
import org.springframework.web.service.registry.ImportHttpServices

@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "realdebrid", types = [RealDebridApi::class])
class RealDebridHttpConfiguration {
    @Bean
    fun realDebridHttpGroup(pacing: RealDebridRequestPacing): RestClientHttpServiceGroupConfigurer =
        RestClientHttpServiceGroupConfigurer { groups ->
            groups.filterByName("realdebrid").forEachClient { _, builder -> builder.requestInterceptor(pacing) }
        }
}

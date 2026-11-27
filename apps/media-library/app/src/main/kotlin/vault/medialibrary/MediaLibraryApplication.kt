package vault.medialibrary

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.web.service.registry.ImportHttpServices
import vault.medialibrary.provider.realdebrid.RealDebridApi
import java.time.Clock

@SpringBootApplication(exclude = [UserDetailsServiceAutoConfiguration::class])
@ConfigurationPropertiesScan
@ImportHttpServices(group = "realdebrid", types = [RealDebridApi::class])
class MediaLibraryApplication {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}

fun main(args: Array<String>) {
    runApplication<MediaLibraryApplication>(*args)
}

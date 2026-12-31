package vault.medialibrary.simkl.account

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.springframework.http.HttpHeaders
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.service.annotation.GetExchange

/** Authenticated Simkl user endpoints (`simkl-authed` HTTP service group). */
internal interface SimklUsersApi {
    @GetExchange("/users/settings")
    fun settings(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklUserSettingsDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklUserSettingsDto(
    val account: AccountDto,
    val user: UserDto,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class AccountDto(val id: String)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UserDto(val name: String? = null)
}

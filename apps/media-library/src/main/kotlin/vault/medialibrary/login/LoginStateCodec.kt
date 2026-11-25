package vault.medialibrary.login

import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.credentials.CredentialCodec

@Component
class LoginStateCodec(private val credentials: CredentialCodec, private val json: JsonMapper) {
    fun decode(bytes: ByteArray): LoginState {
        val tree = credentials.decode(bytes, JsonNode::class.java)
        // Stable discriminator names preserve current attempts; older attempts require reapproval.
        if (!tree.has("stage")) throw LoginExpired("Login format changed; cancel this attempt and start again")
        return json.treeToValue(tree, LoginState::class.java)
    }
}

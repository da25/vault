package vault.medialibrary.connection

class ConnectionNotFound : RuntimeException("Connection not found")
class ConnectionBusy : RuntimeException("Connection credentials changed or are being refreshed; retry shortly")
class ConnectionReauthorizationRequired : RuntimeException("Real-Debrid authorization was rejected; sign in again")

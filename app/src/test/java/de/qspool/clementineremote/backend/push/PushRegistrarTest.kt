package de.qspool.clementineremote.backend.push

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.protobuf.ByteString
import de.qspool.clementineremote.backend.pairing.Base64Url
import de.qspool.clementineremote.backend.pairing.Pairing
import de.qspool.clementineremote.backend.pairing.PairingStore
import de.qspool.clementineremote.backend.pairing.PskSocket
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushEncryptionAlgorithm
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushService
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushSignatureAlgorithm
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.PushSigningKey
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestReportPushRegistration
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What each Clementine is told about where to push, and the subscriptions asked for. */
@RunWith(RobolectricTestRunner::class)
class PushRegistrarTest {

    /** Writes down what it's asked for. */
    private class FakeProvider : PushProvider {
        val asked = ArrayList<String>()

        override fun subscribe(serverId: String, signingKey: String) {
            asked += "subscribe $serverId $signingKey"
        }

        override fun unsubscribe(serverId: String) {
            asked += "unsubscribe $serverId"
        }

        fun take(): List<String> = asked.toList().also { asked.clear() }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val provider = FakeProvider()
    private val pairings = PairingStore(context)
    private val subscriptions = PushSubscriptions(context)
    private var enabled = true
    private val registrar = PushRegistrar(subscriptions, pairings, provider) { enabled }
    private val sent = ArrayList<RequestReportPushRegistration>()

    private val signingKey = ByteArray(65) { 4 }
    private val otherKey = ByteArray(65) { 5 }
    private val subscription = PushSubscription(
        "https://push.example/zem", Base64Url.encode(ByteArray(65) { 6 }), Base64Url.encode(ByteArray(16) { 7 }))

    private fun send(message: ClementineMessage) {
        assertEquals(MsgType.REPORT_PUSH_REGISTRATION, message.messageType)
        sent += message.message.requestReportPushRegistration
    }

    private fun takeSent(): List<RequestReportPushRegistration> = sent.toList().also { sent.clear() }

    private fun key(bytes: ByteArray, algorithm: PushSignatureAlgorithm = PushSignatureAlgorithm.PUSH_SIGNATURE_ALGORITHM_ES256) =
        PushSigningKey.newBuilder().setAlgorithm(algorithm).setPublicKey(ByteString.copyFrom(bytes)).build()

    private fun info(vararg keys: PushSigningKey, serverId: String = ZEM) = ResponseClementineInfo.newBuilder()
        .setServerId(serverId)
        .addFeatures(ServerFeature.SERVER_FEATURE_PUSH)
        .addAllPushSigningKeys(keys.toList())
        .build()

    @Test
    fun asksForASubscriptionAndTellsClementine() {
        registrar.connected(info(key(signingKey)), ::send)
        assertEquals(listOf("subscribe $ZEM ${Base64Url.encode(signingKey)}"), provider.take())
        assertEquals(emptyList<Any>(), takeSent())

        registrar.subscribed(ZEM, subscription)
        val registration = takeSent().single()
        assertEquals(PushService.PUSH_SERVICE_WEB_PUSH, registration.service)
        assertEquals("https://push.example/zem", registration.webPush.endpoint)
        assertEquals(
            PushEncryptionAlgorithm.PUSH_ENCRYPTION_ALGORITHM_P256_AES128GCM, registration.webPush.encryptionAlgorithm)
        assertEquals(PushSignatureAlgorithm.PUSH_SIGNATURE_ALGORITHM_ES256, registration.webPush.signatureAlgorithm)
        assertEquals(65, registration.webPush.publicKey.size())
        assertEquals(16, registration.webPush.authSecret.size())

        // The service says it again each time it's asked.
        registrar.subscribed(ZEM, subscription)
        assertEquals(emptyList<Any>(), takeSent())
    }

    @Test
    fun tellsClementineOnEachConnectionWithTheLastCount() {
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(ZEM, subscription)
        takeSent()

        pairings.put(Pairing(ZEM, "AAAAAAAAAAAAAAAAAAAAAA", ByteArray(32), PskSocket.X25519))
        pairings.takePush(ZEM, 7)
        registrar.connected(info(key(signingKey)), ::send)
        val registration = takeSent().single()
        assertEquals("https://push.example/zem", registration.webPush.endpoint)
        assertEquals(7, registration.lastCount)
    }

    @Test
    fun aNewSigningKeyNeedsANewSubscription() {
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(ZEM, subscription)
        takeSent()
        provider.take()

        registrar.connected(info(key(otherKey)), ::send)
        assertEquals(
            listOf("unsubscribe $ZEM", "subscribe $ZEM ${Base64Url.encode(otherKey)}"), provider.take())
        assertEquals(emptyList<Any>(), takeSent())
        assertNull(subscriptions.get(ZEM))
    }

    @Test
    fun usesTheFirstKeyItKnows() {
        registrar.connected(
            info(
                key(ByteArray(1952), PushSignatureAlgorithm.PUSH_SIGNATURE_ALGORITHM_UNSPECIFIED),
                key(signingKey), key(otherKey),
            ),
            ::send,
        )
        assertEquals("subscribe $ZEM ${Base64Url.encode(signingKey)}", provider.take().last())

        registrar.connected(info(serverId = MARVIN), ::send)
        assertEquals(emptyList<String>(), provider.take())
        assertEquals(emptyList<Any>(), takeSent())
    }

    @Test
    fun leavesAClementineThatDoesntPushAlone() {
        val info = ResponseClementineInfo.newBuilder().setServerId(ZEM).addPushSigningKeys(key(signingKey)).build()
        registrar.connected(info, ::send)
        assertEquals(emptyList<String>(), provider.take())
        assertEquals(emptyList<Any>(), takeSent())
    }

    @Test
    fun turningItOffEndsEverySubscription() {
        registrar.connected(info(key(signingKey), serverId = MARVIN), ::send)
        registrar.subscribed(MARVIN, subscription)
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(ZEM, subscription)
        takeSent()
        provider.take()

        enabled = false
        registrar.settingChanged()
        assertEquals(setOf("unsubscribe $ZEM", "unsubscribe $MARVIN"), provider.take().toSet())
        val registration = takeSent().single()
        assertFalse(registration.hasWebPush())
        assertEquals(PushService.PUSH_SERVICE_UNSPECIFIED, registration.service)

        // The other one hears of it when the phone next connects.
        registrar.connected(info(key(signingKey), serverId = MARVIN), ::send)
        assertFalse(takeSent().single().hasWebPush())

        enabled = true
        registrar.settingChanged()
        assertEquals("subscribe $MARVIN ${Base64Url.encode(signingKey)}", provider.take().last())
    }

    @Test
    fun anotherPushServiceIsAskedForEverySubscription() {
        registrar.connected(info(key(otherKey), serverId = MARVIN), ::send)
        registrar.subscribed(MARVIN, subscription)
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(ZEM, subscription)
        takeSent()
        provider.take()

        registrar.serviceChanged()
        assertEquals(
            setOf("subscribe $ZEM ${Base64Url.encode(signingKey)}", "subscribe $MARVIN ${Base64Url.encode(otherKey)}"),
            provider.take().toSet(),
        )
        // The addresses from the one before are no use any more.
        assertNull(subscriptions.get(ZEM))
        assertNull(subscriptions.get(MARVIN))

        registrar.subscribed(ZEM, subscription.copy(endpoint = "https://other.example/zem"))
        assertEquals("https://other.example/zem", takeSent().single().webPush.endpoint)

        enabled = false
        registrar.serviceChanged()
        assertEquals(emptyList<String>(), provider.take())
    }

    @Test
    fun tellsOnlyTheClementineConnected() {
        registrar.connected(info(key(signingKey), serverId = MARVIN), ::send)
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(MARVIN, subscription)
        assertEquals(emptyList<Any>(), takeSent())
        assertEquals(subscription, subscriptions.get(MARVIN))
    }

    @Test
    fun tellsClementineWhenTheServiceEndsTheSubscription() {
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(ZEM, subscription)
        takeSent()
        registrar.unsubscribed(ZEM)
        assertFalse(takeSent().single().hasWebPush())
    }

    @Test
    fun aSubscriptionThatCameTooLateIsEnded() {
        registrar.connected(info(key(signingKey)), ::send)
        registrar.forget(ZEM)
        provider.take()
        registrar.subscribed(ZEM, subscription)
        assertEquals(listOf("unsubscribe $ZEM"), provider.take())
        assertEquals(emptyList<Any>(), takeSent())
        assertNull(subscriptions.get(ZEM))
    }

    @Test
    fun neverGivesClementineAnEndpointInTheClear() {
        assertNull(subscription.copy(endpoint = "http://push.example/zem").toProto())
        registrar.connected(info(key(signingKey)), ::send)
        registrar.subscribed(ZEM, subscription.copy(endpoint = "http://push.example/zem"))
        assertFalse(takeSent().single().hasWebPush())
    }

    private companion object {
        const val ZEM = "4f1c2d6e-8a0b-4c8e-9b7a-2e3f5d6c7b8a"
        const val MARVIN = "9d3b1c55-0a7e-4a43-8f5e-6f2b7f0a1c21"
    }
}

package hyunh.artemis.sdk.internal

import java.io.InputStream
import java.io.OutputStream

/**
 * SDK가 Host의 접속을 기다리는 소켓의 추상.
 *
 * 실제 구현은 Android 로컬 소켓([LocalSocketBinder])이다. 테스트는 기기 없이 도는 구현으로 바꿔 끼운다.
 */
internal fun interface EndpointBinder {
    /** 소켓을 열고 바인드한다. 이름이 이미 쓰이고 있으면 예외를 던진다. */
    fun bind(): ServerEndpoint
}

internal interface ServerEndpoint {
    /** 다음 접속까지 블록한다. */
    fun accept(): PeerConnection

    fun close()
}

/** 수락한 접속 하나. */
internal interface PeerConnection {
    /** 접속한 상대 프로세스의 UID. 알 수 없으면 예외를 던진다. */
    fun peerUid(): Int

    val input: InputStream
    val output: OutputStream

    /** 양방향을 닫는다. 다른 스레드에서 블록 중인 읽기도 깨워야 한다. 여러 번 불러도 되고 예외를 던지지 않는다. */
    fun close()
}

/** 접속을 수락할 상대인지 판정한다. */
internal object PeerPolicy {
    private const val ROOT_UID = 0
    private const val SHELL_UID = 2000

    /**
     * adb를 거친 접속만 받는다. adbd는 보통 shell(2000)로, `adb root` 후에는 root(0)로 돈다.
     * 같은 기기의 다른 앱(UID 10000 이상)과 시스템 프로세스는 거부한다.
     */
    fun isAllowed(uid: Int): Boolean = uid == ROOT_UID || uid == SHELL_UID
}

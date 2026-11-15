package hyunh.artemis.proto

/** SDK와 Host가 공유하는 프로토콜 상수. */
object ArtemisProtocol {
    /**
     * 깨지는 변경 단위의 프로토콜 버전. 양측의 값이 같아야 연결한다.
     * 하위 호환되는 필드·메시지 추가로는 올리지 않는다.
     */
    const val VERSION: Int = 1
}

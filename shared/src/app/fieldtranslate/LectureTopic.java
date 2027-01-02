package app.fieldtranslate;

/** Fixed public vocabulary. Neither side accepts free-form context from a device. */
public enum LectureTopic {
    GENERAL("일반 강연", "Public conference talk and audience questions",
        "keynote", "기조연설", "panel discussion", "패널 토론", "Q&A", "질의응답"),
    SOFTWARE("AI·소프트웨어", "Artificial intelligence, computing and software architecture",
        "edge computing", "엣지 컴퓨팅", "on-device AI", "온디바이스 AI", "inference", "추론",
        "computer vision", "컴퓨터 비전", "NPU", "NPU", "multimodal AI", "멀티모달 AI",
        "latency", "지연 시간", "AI agent", "AI 에이전트", "API", "API"),
    ROBOTICS("로봇·센서", "Robotics, perception and navigation",
        "sensor fusion", "센서 융합", "obstacle detection", "장애물 감지", "depth camera", "깊이 카메라",
        "LiDAR", "라이다", "IMU", "IMU", "SLAM", "SLAM", "time of flight", "비행 시간",
        "point cloud", "포인트 클라우드", "object tracking", "객체 추적"),
    MOBILITY("모빌리티", "Mobility, vehicle safety and autonomous driving",
        "braking distance", "제동 거리", "stopping distance", "정지 거리", "ADAS", "ADAS",
        "collision avoidance", "충돌 회피", "blind spot", "사각지대", "autonomous driving", "자율주행"),
    ACCESS("접근성·보조공학", "Accessibility and assistive technology",
        "assistive technology", "보조공학", "haptic feedback", "햅틱 피드백", "screen reader", "화면 읽기 프로그램",
        "low vision", "저시력", "accessible design", "접근성 설계", "mobility aid", "이동 보조기기"),
    BUSINESS("스타트업·투자", "Startup founders, venture capital funds and enterprise software",
        "venture capital", "벤처 캐피털", "angel investor", "엔젤 투자자", "B2B SaaS", "B2B SaaS",
        "early stage investing", "초기 단계 투자", "seed funding", "시드 투자", "investment fund", "투자 펀드",
        "portfolio company", "포트폴리오 기업", "founder", "창업자", "enterprise software", "기업용 소프트웨어"),
    EVERYDAY("일상 표현", "Everyday spoken English in travel and hospitality",
        "boarding pass", "탑승권", "shuttle bus", "셔틀버스", "baggage claim", "수하물 찾는 곳");

    public final String label, domain;
    private final String[] pairs;

    LectureTopic(String label, String domain, String... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException();
        this.label = label;
        this.domain = domain;
        this.pairs = pairs;
    }

    public int count() { return pairs.length / 2; }
    public String source(int i) { return pairs[2*i]; }
    public String target(int i) { return pairs[2*i+1]; }
}

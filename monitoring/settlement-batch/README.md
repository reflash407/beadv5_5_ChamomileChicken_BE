# 정산 배치 실패 알림

정산 배치의 로그에 있는 `runId`와 `jobExecutionId`로 같은 실행의 로그와 Spring Batch 이력을 연결한다. **배치 실행기 → Loki → Alertmanager → Slack** 경로에서 로그 확인과 알림 발송을 나누고, Slack 채널과 웹훅은 Alertmanager 수신기에서 관리한다.

1. 기존 배치 로그 수집기에서 실행 출력을 Loki로 보낸다. 예시 규칙은 `job="settlement-batch"`와 환경별 `environment` 라벨을 사용한다.
2. [Loki 규칙](loki.rules.example.yml)을 Ruler에 등록하고 기존 Alertmanager 주소로 경보를 보낸다. 완료하지 못한 배치의 종료 로그에서 Job 이름, 실행 ID와 상태를 읽는다.
3. [Alertmanager 예시](alertmanager.example.yml)의 자식 경로와 이름이 붙은 수신기를 기존 설정에 추가한다. [Slack 템플릿](settlement-batch-slack.tmpl)을 마운트하고 실제 채널명과 웹훅 시크릿을 설정한다. 예시의 루트 경로는 이 경보만 독립적으로 확인할 때 사용한다.

알림에는 실행 식별자와 상태를 담는다. Spring Batch 이력에서는 `BATCH_JOB_EXECUTION.JOB_EXECUTION_ID`로 실행을 확인할 수 있다. Loki의 10분 감지 구간이 끝나는 것은 실패가 복구됐다는 신호가 아니므로 Slack에 자동 해제 메시지를 보내지 않는다. 강제 종료, JVM 시작 실패, 예약 실행 누락은 배치 리스너가 로그를 남기기 전에 일어날 수 있으므로 실행 환경의 종료 코드와 스케줄러 이력에서 감시한다.

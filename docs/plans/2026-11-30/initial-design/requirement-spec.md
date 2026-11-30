# 요구사항 명세서 - connection-pool-lab 첫 설계 문서

1. 목표, 대상: 새 저장소 storage-labs/connection-pool-lab 의 README.md(질문, 처음 가설, 베이스라인, 견줄 방식, 잴 것, 진행 순서)를 쓴다. 코드와 측정은 이번 범위가 아니다.
2. 경계, 불변식: 측정하지 않은 것을 결과처럼 적지 않는다. 가설은 가설로, 저장소 밖 개념은 [일반 지식 - 확인 필요]로 표시한다. 합격 기준은 측정 전에 ADR에서 정한다고 적고 여기서 수치를 지어내지 않는다. 금지문자 0(ASCII 문장부호).
3. 기준소스: lab/README.md(진행 방식, 실험 환경), seat-reservation-lab의 README와 ADR-002(풀 크기 측정), 2026-11-30 사용자 진술.
4. 금지영역: 다른 저장소의 파일, lab/README.md(목록 갱신은 저장소를 공개한 뒤 따로). 회사 이름과 면접관에 관한 내용을 공개 문서에 적지 않는다.
5. 검증 방법: 금지문자 grep, seat-reservation-lab을 인용한 수치를 원문과 대조.
6. stakes: 낮음(새 문서, 실행물 없음).

자율성: auto
load-bearing 가정: 실험 환경(서버 PC 16스레드 31GB, 별도 부하 PC, Docker로 CPU 제한)이 seat-reservation-lab 때와 같다.
기본으로 정한 것: 저장소 이름 connection-pool-lab. 스택은 seat-reservation-lab과 같게(Kotlin, Spring Boot, HikariCP, PostgreSQL 16, k6) - 앞 실험의 측정 하네스와 수치를 그대로 견줄 수 있다. 첫 커밋은 main에 README와 작업 기록만. GitHub 저장소 생성과 push는 사용자 확인 뒤.

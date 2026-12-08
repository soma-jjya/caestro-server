# AWS → OCI 이전 (초안, 2026-12)

AI·SW 마에스트로 AWS 지원 종료에 맞춰 운영을 OCI Always Free 로 옮긴다.
목표: **무료 한도 안(A1 4 OCPU · 24GB)에서 지금 기능 그대로**, 코드는 최소로 고친다.

## 구성
```
사용자 ─ Cloudflare(DNS · HTTPS · Workers 웹 · 사진 캐시)
            │ api.peakpic.app
   OCI A1 VM 1대 (4 OCPU · 24GB, Ubuntu arm64)
     caddy ─ app-a · app-b (한 대씩 교체 = 무중단 배포)
     valkey (Redis 호환: pub/sub · 연결 상태 · Streams · 레이트 리밋, AOF)
     mysql  (HeatWave 무료가 되면 그쪽으로)
     coturn (TURN 중계) · prometheus · grafana
     festival (큰 축제 때만, --profile festival)
   OCI Object Storage (사진 · DB 백업, S3 호환 API)
```

## 메모리 배분 (24GB 중)
| 컨테이너 | 상한 |
|---|---|
| app-a · app-b | 3GB × 2 |
| mysql | 4GB |
| valkey | 2GB (maxmemory 1.5GB, noeviction) |
| prometheus · grafana · caddy · coturn | 약 2.3GB |
| festival (필요할 때만) | 3GB |
| 남는 여유 | 약 6GB 이상 |

## 진행 순서 (체크리스트)

### 0. 계정
- [x] 홈 리전: **오사카 ap-osaka-1** (바꿀 수 없음). 무료 자원은 홈 리전에서만
- [ ] 개인정보 처리방침에 국외 이전(일본 · Oracle · 이전 항목 · 시기와 방법 · 보관 기간) 추가 — 이전 전에
- [ ] Pay As You Go 로 업그레이드(무료 한도 안은 0원, 유휴 회수 대상에서 빠짐) + 예산 알림 1달러

### 1. 네트워크 · VM
- [ ] VCN 마법사(인터넷 연결 포함)로 VCN 생성
- [ ] 보안 목록 인바운드: 22/tcp(내 IP만) · 80 · 443/tcp · TURN 3478/udp·tcp · TURN 중계 범위(turnserver.conf 의 min/max-port)
- [x] A1 VM `peakpic-prod`: 지금 **1 OCPU / 6GB**(12/3, 오사카 자리 부족으로 작게 시작 — 전환 전 2 OCPU / 12GB 이상으로 키울 것), Ubuntu 24.04 aarch64, 부팅 볼륨 100GB. "Out of capacity" 면 다른 AD · 시간 두고 재시도
- [ ] **Ubuntu 안 iptables 도 열기**(OCI Ubuntu 이미지는 기본 차단): 80 · 443 · 3478 · 중계 범위 → `netfilter-persistent save`
- [ ] Docker · compose 플러그인 설치, `/opt/peakpic` 에 이 폴더와 `infra/monitoring` 배치

### 2. 저장소
- [x] Object Storage 버킷: `peakpic-fill-images`, `peakpic-catalog-assets`, `peakpic-backups`(비공개)
- [x] 사용자 → 고객 비밀 키(Customer Secret Key) 발급(My profile → Tokens and keys) → secrets/app.yml 의 access/secret
- [x] 네임스페이스 확인 → S3 endpoint `https://<namespace>.compat.objectstorage.ap-osaka-1.oraclecloud.com` 을 VM `.env` 의 `S3_ENDPOINT` 에(공개 저장소라 값은 적지 않는다)
- [ ] 버킷 수명 주기(네컷 fills/ 7일 등)를 S3 설정과 같게
- [ ] 카탈로그 에셋 CDN: CloudFront 대신 Cloudflare 앞단(정할 것: 공개 버킷 + Cloudflare 캐시, 또는 Worker 프록시)

### 3. 앱 설정 · 배포 (#297)
- [x] 자바 코드 변경 없음: 프로필 `oci` 하나만 켜고(`prod` 는 Secrets Manager 를 읽으려다 실패) `secrets/application-oci.yml` 을 `/app/config/` 에 마운트, DB · Redis · 저장소 연결은 환경 변수
- [x] S3 호환 저장소: endpoint · path-style 설정만으로 올리기 · 서명 주소(10분) 받기 확인(`smoke.py`)
- [x] 배포 워크플로 `.github/workflows/deploy-oci.yml`(수동 실행): arm64 러너에서 이미지 빌드 → SSH 로 VM 에 올림(레지스트리 없음) → `deploy.sh <sha>` 로 한 대씩 교체
- [ ] 저장소 Secrets 등록: `OCI_HOST` · `OCI_SSH_KEY`(배포 전용 키) · `OCI_KNOWN_HOSTS`

### 4. 데이터 이전
- [ ] 쓰기 멈추는 시간(점검 공지) 정하기 — 새벽
- [ ] MySQL: `mysqldump --single-transaction --routines` → VM 의 mysql 로 복원 → 행 수 비교
- [ ] 사진: `rclone sync` S3 → OCI 버킷 → 개수 · 용량 비교
- [x] Redis: 리프레시 토큰(`refresh:*`) · 탈퇴 표시(`withdrawn:*`)는 옮겨야 로그인이 유지된다(`redis-copy.py`). 연결 상태 · 알림 Streams 는 옮기지 않는다

### 5. 전환
- [ ] Cloudflare DNS TTL 을 미리 짧게 → `api` 레코드를 VM 공인 IP 로
- [ ] 앱 로그인 · 미러링 연결 · 네컷 저장 · 푸시 · 결제 확인 · 문의 접수 실기기 확인
- [ ] TURN: 앱이 받는 turn.host 를 새 주소로, 다른 통신망끼리 연결 확인

### 6. 백업 · 감시
- [x] 매일 03:00 `backup-db.sh`(cron `0 18 * * *` UTC) → `peakpic-backups`, 7일 보관
- [ ] 부팅 볼륨 백업 정책(무료 백업 5개 한도 안)
- [ ] 인스턴스 "자동 재시작"(가용성 설정) 켜기, 컨테이너 `restart: always`
- [x] Prometheus 대상 주소를 컨테이너 이름(app-a:8080, app-b:8080)으로(`prometheus.yml`, 토큰은 `make-metrics-token.sh`)

### 7. AWS 정리 (전환 확인 뒤)
- [ ] 축제 전용 런타임 · 모니터링 EC2 · ALB · ASG · RDS · ElastiCache · NAT · EIP(coturn)
- [ ] S3 버킷(백업 받은 뒤) · CloudFront · ECR · Secrets Manager(삭제 예약) · CloudWatch 알람 · Lambda(알람 분석)
- [ ] Billing 에서 남은 과금 0 확인

## 전환 순서서 (새벽 5시 전후, 멈추는 시간 약 3분)

미리 확인: 최근 14일 04~06시(한국 시간)에는 미러링 연결이 한 번도 없었고 요청이 가장 적다. 정리 배치(13~15시) · 09시 알림 · OCI 백업(03시)과 겹치지 않는다.

| 때 | 어디서 | 할 일 |
|---|---|---|
| 전날 | Cloudflare | `api` 레코드 TTL 을 1분으로 |
| 전날 | Mac → VM | 리허설 한 번: `./cutover-mac.sh` → VM `./cutover-vm.sh rehearsal` → `smoke.py` |
| 10분 전 | Mac → VM | 사진 미리: `./cutover-mac.sh photos` → VM `./cutover-vm.sh photos` |
| **0** | AWS 콘솔 | 오토스케일링 그룹 최소 · 원하는 용량 0 → 대상 그룹에 정상 대상이 없어질 때까지 기다림 (여기부터 멈춤) |
| 바로 | Cloudflare | `api` 를 A 레코드 = VM 공인 IP, DNS only(회색 구름) 로 |
| 바로 | Mac | `./cutover-mac.sh data` (DB 덤프 · 행 수 · Redis 로그인 정보 → VM) |
| 이어서 | VM | `SKIP_PHOTOS=1 ./cutover-vm.sh final` (복원 · 행 수 대조 · 운영 주소 · 푸시 켬 · 앱 기동) — "끝 (final)" 이 나오면 서비스 재개 |
| 확인 | Mac | `smoke.py` · `turn-check.py` · `ws-check.py` 를 `https://api.peakpic.app` 으로, 실기기로 로그인 유지 · 미러링 · 푸시 |

되돌리기(문제가 있을 때): Cloudflare `api` 를 원래 CNAME(ALB)으로 → 오토스케일링 그룹 용량을 원래대로. 그 사이 OCI 에 쌓인 데이터는 버린다(새벽이라 거의 없음). VM 의 `.env.before-cutover` · `secrets/application-oci.yml.before-cutover` 가 전환 전 설정이다.

전환 뒤 할 일: main 병합 시 AWS 로 가는 자동 배포(`deploy.yml`)를 끄고 `deploy-oci.yml` 을 기본으로, AWS 알람 · 알람 분석 Lambda 를 대신할 알림, 임시 IAM 정책 3개(`oci-migration-*`) 삭제, VM 의 `~/.oci` API 키 삭제.

## 위험과 받아들인 것
- VM 1대라 VM 자체가 멈추면 전체가 멈춘다. 대신 DB 백업은 VM 바깥(Object Storage)에 둔다.
- 홈 리전이 오사카라 API 왕복이 수십 ms 늘고, TURN 중계(약 3%)는 영상이 일본을 거친다. P2P 영상은 영향 없음.
- 축제마다 VPC · DB 를 따로 만드는 AWS 구조(peakpic-b2b-server/infra)는 OCI 무료로 옮기지 않는다. 코드는 저장소에 보관.

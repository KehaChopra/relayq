# Running on AWS EC2

This runs the whole Compose stack on one instance. It is a demo setup, not a highly available one.

**Set up a billing alert first** (Billing > Budgets), and check current EC2 prices for your region.

1. Launch an Ubuntu 24.04 instance with at least 4 GB of memory and 20 GB of disk, such as `t3.medium`.
2. In its security group, allow only SSH (port 22), and only from your own IP address. Do not open 8080,
   3000 or 9090: Compose keeps them private, and you will reach them through SSH.
3. Connect, then install Docker and start RelayQ:

   ```bash
   sudo apt-get update && sudo apt-get install -y docker.io docker-compose-v2 git
   sudo usermod -aG docker ubuntu && exit   # reconnect after this
   ```

   ```bash
   git clone https://github.com/KehaChopra/relayq.git && cd relayq
   sed -E 's/^([A-Z_]+)=$/echo "\1=$(openssl rand -hex 24)"/e' .env.example > .env && chmod 600 .env
   docker compose up -d --build
   ./scripts/smoke.sh
   ```

4. From your own computer, open a tunnel, then visit <http://localhost:3000> for Grafana. The user is
   `admin` and the password is in `.env` on the instance.

   ```bash
   ssh -L 8080:localhost:8080 -L 3000:localhost:3000 ubuntu@YOUR_INSTANCE_IP
   ```

5. **Terminate the instance when you finish**, and check that its disk was deleted too.

Next steps for a real deployment: PostgreSQL on RDS with a standby, workers in an Auto Scaling group, and
secrets in AWS Secrets Manager.

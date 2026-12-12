#!/usr/bin/env bash
# Hai VM KVM giúp mỗi Kubernetes có bộ giới hạn inotify và vòng đời riêng.
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "$0")/../.." && pwd -P)"
cd "$root"
source deploy/cell-local/versions.env
source deploy/multi-cell/versions.env
state="$(realpath -m "$root/local/two-cells")"
network=bzn-mc-net
image=bzn/multi-cell-qemu:local

function fetch_checked() {
    local url="$1" checksum="$2" algorithm="$3" dest="$4"
    if [[ ! -f "$dest" ]]; then
        curl -fsSL --retry 2 --max-time 180 -o "$dest.part" "$url"
        printf '%s  %s\n' "$checksum" "$dest.part" | "$algorithm" -c -
        mv "$dest.part" "$dest"
    fi
    printf '%s  %s\n' "$checksum" "$dest" | "$algorithm" -c -
}

function tools() {
    [[ -r /dev/kvm && -w /dev/kvm && "$(uname -m)" == x86_64 ]] || {
        printf 'Cần Linux x86_64 với quyền truy cập KVM.\n' >&2
        return 1
    }
    install -d -m 700 "$state"
    chmod 700 "$state"
    if ! docker image inspect "$image" >/dev/null 2>&1; then
        docker build -t "$image" -f deploy/multi-cell/Qemu.Dockerfile deploy/multi-cell
    fi
    local releases="https://github.com/k3s-io/k3s/releases/download/$K3S_RELEASE"
    local debian="https://cloud.debian.org/images/cloud/bookworm/$DEBIAN_BUILD"
    fetch_checked "$debian/debian-12-genericcloud-amd64-$DEBIAN_BUILD.qcow2" "$DEBIAN_SHA512" sha512sum "$state/debian-12-genericcloud-amd64.qcow2"
    fetch_checked "$releases/k3s" "$K3S_SHA256" sha256sum "$state/k3s"
    fetch_checked "$releases/k3s-airgap-images-amd64.tar.zst" "$K3S_IMAGES_SHA256" sha256sum "$state/k3s-airgap-images-amd64.tar.zst"
    fetch_checked "https://dl.k8s.io/release/$KUBECTL_VERSION/bin/linux/amd64/kubectl" "$KUBECTL_SHA256" sha256sum "$state/kubectl"
    chmod 700 "$state/kubectl"
    if [[ ! -f "$state/ssh-key" ]]; then
        ssh-keygen -q -N '' -t ed25519 -f "$state/ssh-key"
    fi
    chmod 600 "$state/ssh-key"
    if ! docker network inspect "$network" >/dev/null 2>&1; then
        docker network create --label bzn.multi-cell=local "$network" >/dev/null
    fi
    [[ "$(docker network inspect -f '{{index .Labels "bzn.multi-cell"}}' "$network")" == local ]]
}

function seed() {
    local guest="$state/vm-$cell"
    install -d -m 700 "$guest"
    if [[ -f "$guest/disk.qcow2" ]]; then
        return
    fi
    cat > "$guest/user-data" <<EOF
#cloud-config
ssh_pwauth: false
users:
  - name: bzn
    lock_passwd: true
    sudo: ALL=(ALL) NOPASSWD:ALL
    ssh_authorized_keys:
      - $(cat "$state/ssh-key.pub")
write_files:
  - path: /etc/systemd/system/k3s.service
    content: |
      [Unit]
      Description=K3s local cell
      After=network-online.target
      Wants=network-online.target
      [Service]
      ExecStart=/usr/local/bin/k3s server --disable=traefik,servicelb,metrics-server,local-storage --cluster-cidr=10.$pod.0.0/16 --service-cidr=10.$service.0.0/16 --cluster-dns=10.$service.0.10 --tls-san=127.0.0.1
      KillMode=process
      LimitNOFILE=1048576
      Delegate=yes
      Restart=on-failure
      [Install]
      WantedBy=multi-user.target
runcmd:
  - [ mkdir, -p, /mnt/seed, /var/lib/rancher/k3s/agent/images ]
  - [ mount, -o, ro, LABEL=cidata, /mnt/seed ]
  - [ install, -m, '0755', /mnt/seed/k3s, /usr/local/bin/k3s ]
  - [ cp, /mnt/seed/k3s-airgap-images-amd64.tar.zst, /var/lib/rancher/k3s/agent/images/ ]
  - [ touch, /var/lib/rancher/k3s/agent/images/.cache.json ]
  - [ umount, /mnt/seed ]
  - [ systemctl, daemon-reload ]
  - [ systemctl, enable, --now, --no-block, k3s ]
EOF
    printf 'instance-id: %s\nlocal-hostname: %s\n' "$vm" "$vm" > "$guest/meta-data"
    vm_tool genisoimage -quiet -output "/lab/vm-$cell/seed.iso" -volid cidata -joliet -rock \
        "/lab/vm-$cell/user-data" "/lab/vm-$cell/meta-data" /lab/k3s /lab/k3s-airgap-images-amd64.tar.zst
    vm_tool qemu-img create -f qcow2 -F qcow2 -b /lab/debian-12-genericcloud-amd64.qcow2 "/lab/vm-$cell/disk.qcow2" 12G
    chmod 600 "$guest/disk.qcow2"
}

function vm_tool() {
    docker run --rm --user "$(id -u):$(id -g)" --mount "type=bind,src=$state,dst=/lab" "$image" "$@"
}

function ssh_transport() {
    ssh -p "$ssh_port" -i "$state/ssh-key" -o IdentitiesOnly=yes -o BatchMode=yes -o ConnectTimeout=2 \
        -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile="$state/known-hosts" "$@"
}

function ssh_guest() {
    ssh_transport bzn@127.0.0.1 "$@"
}

function kube() {
    "$state/kubectl" --kubeconfig "$state/$cell.kubeconfig" "$@"
}

function wait_for_cell() {
    local boot_id registered_boot
    for _ in $(seq 1 75); do
        if boot_id="$(ssh_guest 'sudo systemctl start --no-block k3s &&
            sudo test -s /etc/rancher/k3s/k3s.yaml && cat /proc/sys/kernel/random/boot_id' 2>/dev/null)"; then
            ssh_guest 'sudo cat /etc/rancher/k3s/k3s.yaml' | sed "s/:6443$/:$api_port/" > "$state/$cell.kubeconfig"
            chmod 600 "$state/$cell.kubeconfig"
            # Sau mất điện, API có thể vẫn trả trạng thái Ready từ lần boot trước.
            registered_boot="$(kube --request-timeout=2s get "node/$vm" -o 'jsonpath={.status.nodeInfo.bootID}' 2>/dev/null || true)"
            if [[ "$registered_boot" == "$boot_id" ]]; then
                kube wait --timeout=60s --for=condition=Ready "node/$vm"
                return
            fi
        fi
        sleep 1
    done
    docker logs --tail 35 "$vm" >&2
    return 1
}

function check_vm() {
    local mounted
    mounted="$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/lab"}}{{.Source}}{{end}}{{end}}' "$vm")"
    [[ "$(docker inspect -f '{{index .Config.Labels "bzn.multi-cell"}}' "$vm")" == local && "$mounted" == "$state" ]] || {
        printf 'VM đang dùng thư mục trạng thái khác. Chạy lệnh từ worktree đã dựng lab.\n' >&2
        return 1
    }
}

function check_ports() {
    if [[ -n "$(ss -H -ltn "sport = :$api_port or sport = :$ssh_port")" ]]; then
        printf 'Port VM %s hoặc %s đang được dùng.\n' "$api_port" "$ssh_port" >&2
        return 1
    fi
}

function start_vm() {
    if docker container inspect "$vm" >/dev/null 2>&1; then
        check_vm
        if [[ "$(docker inspect -f '{{.State.Running}}' "$vm")" != true ]]; then
            check_ports
            docker start "$vm" >/dev/null
        fi
    else
        local memory="${BZN_MC_VM_MEMORY_MB:-2048}"
        [[ "$memory" =~ ^[1-9][0-9]+$ ]] || { printf 'Dung lượng VM phải là số MiB nguyên.\n' >&2; return 1; }
        check_ports
        seed
        docker run -d --name "$vm" --label bzn.multi-cell=local --network "$network" \
            --cap-drop=ALL --security-opt=no-new-privileges --device=/dev/kvm \
            --group-add "$(stat -c %g /dev/kvm)" \
            --user "$(id -u):$(id -g)" -p "127.0.0.1:$api_port:6443" -p "127.0.0.1:$ssh_port:2222" \
            --mount "type=bind,src=$state,dst=/lab" "$image" \
            qemu-system-x86_64 -accel kvm -cpu host -smp 2 -m "$memory" -display none -vga std -serial stdio -monitor none -no-reboot \
            -drive "file=/lab/vm-$cell/disk.qcow2,format=qcow2,if=virtio" \
            -drive "file=/lab/vm-$cell/seed.iso,media=cdrom,readonly=on" \
            -nic user,model=virtio-net-pci,hostfwd=tcp::6443-:6443,hostfwd=tcp::2222-:22 >/dev/null
    fi
    wait_for_cell
    ss -ltnH "sport = :$api_port or sport = :$ssh_port"
}

function gateway_relay() {
    local container pid
    check_vm
    container="$(kube -n bzn-cell --request-timeout=5s get pods -l app=gateway --field-selector=status.phase=Running \
        -o 'jsonpath={.items[0].status.containerStatuses[0].containerID}')"
    [[ "$container" =~ ^containerd://[a-f0-9]{64}$ ]]
    pid="$(ssh_guest "sudo /usr/local/bin/k3s crictl inspect ${container#containerd://}" \
        | python3 -c 'import json,sys; print(int(json.load(sys.stdin)["info"]["pid"]))')"
    [[ "$pid" =~ ^[0-9]+$ && "$pid" -gt 1 ]]
    forwarded_dir="$(ssh_guest 'mktemp -d /tmp/bzn-forward.XXXXXXXX')"
    [[ "$forwarded_dir" =~ ^/tmp/bzn-forward\.[A-Za-z0-9]{8}$ ]]
    trap 'ssh_guest "rm -f $forwarded_dir/relay.py $forwarded_dir/gateway.sock; rmdir $forwarded_dir" >/dev/null 2>&1 || true' EXIT
    trap 'exit 143' TERM
    ssh_guest "cat > $forwarded_dir/relay.py" <deploy/multi-cell/gateway-forward.py
    ssh_guest "exec sudo nsenter -t $pid -n setpriv --reuid=\$(id -u) --regid=\$(id -g) --init-groups \
        python3 $forwarded_dir/relay.py $forwarded_dir/gateway.sock"
}

function gateway_forward() {
    local port="$1" socket="$2"
    check_vm
    [[ "$port" =~ ^[0-9]{4,5}$ && "$port" -le 65535 ]]
    [[ "$socket" =~ ^/tmp/bzn-forward\.[A-Za-z0-9]{8}/gateway\.sock$ ]]
    [[ -z "$(ss -H -ltn "sport = :$port")" ]] || {
        printf 'Cổng loopback %s đã có tiến trình sử dụng.\n' "$port" >&2; return 1;
    }
    ssh_transport -T -o ExitOnForwardFailure=yes -o ControlPath=none \
        -L "127.0.0.1:$port:$socket" bzn@127.0.0.1 'printf "BZN_FORWARD_READY\n"; exec cat >/dev/null'
}

action="${1:-}"
if (( $# )); then shift; fi
if [[ "$action" == tools ]]; then
    tools
    exit
fi
cell="${1:-}"
if (( $# )); then shift; fi
case "$cell" in
    a) api_port=46440
        ssh_port=46442
        pod=61
        service=71 ;;
    b) api_port=46441
        ssh_port=46443
        pod=62
        service=72 ;;
    *) printf 'Chọn ô a hoặc b.\n' >&2; exit 2 ;;
esac
vm="bzn-mc-vm-$cell"
case "$action" in
    start) start_vm ;;
    kill) check_vm && docker kill "$vm" >/dev/null ;;
    kube) kube "$@" ;;
    ssh) ssh_guest "$@" ;;
    gateway-relay) gateway_relay ;;
    gateway-forward) gateway_forward "$@" ;;
    *) printf 'Dùng vm.sh {tools|start a|start b|kube a ...|kube b ...}\n' >&2; exit 2 ;;
esac

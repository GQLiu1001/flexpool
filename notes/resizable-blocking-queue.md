# ResizableCapacityLinkedBlockingQueue 核心原理笔记

## 一、底层单向链表：入队与出队竖向流程图

> 核心前提：构造方法 `this.last = this.head = new Node<>(null);` 只 `new` 了**一次**，所以初始时 `head` 和 `last` 存的是**同一个哨兵对象的内存地址**（例如 `0x00`）。

### 1. 初始状态（空队列）

```text
head (0x00) ──┐
last (0x00) ──┴─▶ [ 盒子#0 (0x00) | item: null ]   ◀── 哨兵节点
                             │
                             ▼
                            null
```

---

### 2. 入队第 1 个元素 `nodeA (Msg1)`

执行 `last = last.next = nodeA;`（假设 `nodeA` 地址为 `0x01`），拆成两步：

**第 2.1 步：`last.next = nodeA;`**
改的是公共对象 `0x00` 的 `next`，所以同样指着 `0x00` 的 `head.next` 也同步指向了 `0x01`！

```text
head (0x00) ──┐
last (0x00) ──┴─▶ [ 盒子#0 (0x00) | item: null ]
                             │ next (刚改成 0x01)
                             ▼
                  [ 盒子#1 (0x01) | item: Msg1 ]
                             │
                             ▼
                            null
```

**第 2.2 步：`last = nodeA;`**
只把 `last` 指针挪到 `0x01`，`head` 不动：

```text
head (0x00) ────▶ [ 盒子#0 (0x00) | item: null ]
                             │ next (0x01)
                             ▼
last (0x01) ────▶ [ 盒子#1 (0x01) | item: Msg1 ]
                             │
                             ▼
                            null
```

---

### 3. 入队第 2 个元素 `nodeB (Msg2)`

执行 `last = last.next = nodeB;`（地址 `0x02`）：

```text
head (0x00) ────▶ [ 盒子#0 (0x00) | item: null ]
                             │ next (0x01)
                             ▼
                  [ 盒子#1 (0x01) | item: Msg1 ]
                             │ next (0x02)
                             ▼
last (0x02) ────▶ [ 盒子#2 (0x02) | item: Msg2 ]
                             │
                             ▼
                            null
```

---

### 4. 出队第 1 次 `dequeue()`（取走 `Msg1`）

```java
Node<E> h = head;         // h = 盒子#0 (0x00)
Node<E> first = h.next;   // first = 盒子#1 (0x01)
h.next = h;               // 盒子#0 指向自己，断开引用方便 GC
head = first;             // head 挪到盒子#1 (0x01)
E x = first.item;         // 掏出 Msg1 准备返回
first.item = null;        // 盒子#1 掏空，晋升为新的哨兵节点
return x;
```

```text
                  [ 盒子#0 (0x00) ]  (已踢出，等待 GC 回收)

head (0x01) ────▶ [ 盒子#1 (0x01) | item: null ]   ◀── 掏出 Msg1 返回，自己变成新哨兵
                             │ next (0x02)
                             ▼
last (0x02) ────▶ [ 盒子#2 (0x02) | item: Msg2 ]
                             │
                             ▼
                            null
```

---

### 5. 出队第 2 次 `dequeue()`（取走 `Msg2`，队列重新变空）

```text
                  [ 盒子#1 (0x01) ]  (已踢出，等待 GC 回收)

head (0x02) ──┐
last (0x02) ──┴─▶ [ 盒子#2 (0x02) | item: null ]   ◀── 掏出 Msg2 返回，又回到空队列状态！
                             │
                             ▼
                            null
```

> **为什么不像 LeetCode 那样直接删掉 `nodeA`？**
> 因为入队只拿 `putLock`（只改 `last`），出队只拿 `takeLock`（只改 `head`）。
> 当队列只剩 1 个元素时，如果出队直接删掉 `nodeA`，就必须去改 `last`（越界碰了入队的地盘），而且并发入队挂在 `nodeA.next` 上的新节点会丢失。
> 用“丢旧哨兵、新节点掏空晋升为新哨兵”的写法，出队全程**不碰 `last`**，让两把锁彻底读写分离、互不干扰！

---

## 二、双锁 + 双休息室（`await` / `signal` / `signalAll`）

### 1. 两间休息室的分工（一个守队头，一个守队尾）

| 休息室 (`Condition`) | 绑定的锁 | 管哪一端 | 谁在里面睡觉（`await`） | 什么时候被叫醒（`signal` / `signalAll`） |
| :--- | :--- | :--- | :--- | :--- |
| **`notEmpty`** | `takeLock` | **队头（出队）** | 没活干的**消费者**（`count == 0`） | 队列刚进了新任务（`c == 0`），或取完后还有存货（`c > 1`） |
| **`notFull`** | `putLock` | **队尾（入队）** | 放不进去的**生产者**（`count >= capacity`） | 刚腾出空位、扩容 `setCapacity`、`clear` / `drainTo`，或放完后还没满（`c + 1 < capacity`） |

### 2. `signal()` 的底层动作（AQS 细节）

> **一句话记住：`signal()` = 发入场券去门外排队抢锁，`unlock()` = 真正开门放人进屋。**

1. 调用 `notEmpty.signal()`：把睡在 `notEmpty` 休息室（条件队列）里的第 1 个线程，挪到 `takeLock` 门外的抢锁队列（同步队列），恢复它的“抢锁资格”。
2. 此时它**还不能立刻执行**，因为当前线程手里还拿着 `takeLock`。
3. 等当前线程执行完 `finally { takeLock.unlock(); }` 释放锁后，被叫醒的线程才能正式抢到 `takeLock`，从 `notEmpty.await()` 这一行醒过来继续往下跑。

### 3. 对比 `synchronized` 的 `wait` / `notify`

| 机制 | 阻塞（去休息室睡觉） | 唤醒一个 | 唤醒全部 | 特点 |
| :--- | :--- | :--- | :--- | :--- |
| `ReentrantLock` + `Condition`（本类使用） | `await()` | `signal()`（按排队顺序唤醒等最久的那个，FIFO） | `signalAll()` | 可建多个休息室（`notFull` / `notEmpty` 互不干扰） |
| `synchronized` + `Object` | `wait()` | `notify()`（随机唤醒一个） | `notifyAll()` | 只有 1 个混合休息室，容易唤醒不该醒的线程 |

### 4. 什么时候用 `signal()`，什么时候用 `signalAll()`？

1. **用 `signal()`（唤醒 1 个）—— 只多出 1 个名额时**
   - 场景：`take()` 取走 1 个元素（只腾出 1 个空位）、`put()` 放入 1 个元素（只多了 1 个任务）。
   - 原因：如果此时用 `signalAll()` 叫醒 100 个等待线程，只有 1 个能抢到名额，剩下 99 个白醒一趟又回去睡觉，浪费 CPU 上下文切换（**惊群效应**）。
   - 配合**级联唤醒**（如 `if (c + 1 < capacity) notFull.signal()`、`if (c > 1) notEmpty.signal()`）：如果还有空位或存货，醒来的线程会顺手接力叫醒下一个同伴，吞吐高且无惊群。

2. **用 `signalAll()`（唤醒全部）—— 一次性释放多个（不确定数量）名额时**
   - 场景 1：`setCapacity(newCapacity)` 扩容（如容量从 10 扩到 100，一口气多出 90 个空位）。
   - 场景 2：`clear()` 清空队列（一口气空出全部名额）。
   - 场景 3：`drainTo()` 批量转移多个元素（一口气多出 `i` 个空位）。

### 5. 三种真实运行水位

- **低峰期（没请求）**：线程池核心线程大部分时间都睡在 `notEmpty.await()` 里（`WAITING` 状态，不占 CPU）；一来新请求（`c == 0`）立刻 `signalNotEmpty()` 叫醒 1 个起来干活。
- **正常半满水位（既不空也不满）**：既不会 `await()`，连跨锁唤醒（`signalNotEmpty()` / `signalNotFull()`）都不会触发，入队和出队各自拿锁全速狂奔。
- **满载期（队列彻底塞满）**：调用 `put()` 的线程进 `notFull.await()` 等空位；而 `ThreadPoolExecutor.execute()` 调用的是非阻塞 `offer()`，满队直接返回 `false`，走创建非核心线程或拒绝策略。

---

## 三、相比 JDK 原生 `LinkedBlockingQueue` 的 5 处核心改造

1. **`capacity` 去掉 `final` 改为 `volatile int`**：允许运行期热更新，并保证多线程可见性。
2. **新增 `setCapacity(int newCapacity)`**：扩容腾出空位时主动调用 `signalNotFullAll()` 唤醒阻塞的生产者。
3. **入队判满全改为 `>=`**：防止缩容后 `count > capacity` 时 `==` 漏判导致无限放行新任务。
4. **出队唤醒条件改为 `c >= capacity && c - 1 < capacity`**：平滑缩容期间不丢存量任务，等存量真正消化到 `< newCapacity` 腾出空位时再唤醒生产者。
5. **`remainingCapacity()` 用 `Math.max(0, capacity - count.get())`**：防止缩容超容时返回负数。

> **为什么 JDK 原生 `LinkedBlockingQueue` 把 `capacity` 写死成 `final`？**
> 1. **性能与不变式极简**：`final` 方便 JIT 做常量优化，且永远满足 `0 <= count <= capacity`，无需处理缩容后的超容中间态；
> 2. **标准库一致性**：同期的 `ArrayBlockingQueue` 底层是定长数组，没法零拷贝直接改容量；
> 3. **时代背景**：JDK 5（2004 年）设计时还没有如今微服务配置中心动态热调参的普及需求。

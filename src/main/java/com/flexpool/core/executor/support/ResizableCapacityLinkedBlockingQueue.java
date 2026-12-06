package com.flexpool.core.executor.support;

import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.util.AbstractQueue;
import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 支持运行时动态调整容量的有界阻塞队列（参考 RabbitMQ VariableLinkedBlockingQueue 与美团动态线程池实践）。
 * <p>
 * 相比 JDK 原生 LinkedBlockingQueue 的 3 处核心改造：
 * 1. capacity 去掉 final 改为 volatile int，零反射支持运行时安全扩缩容；
 * 2. put / offer / remainingCapacity 全部采用 >= 判断，避免缩容后（count > capacity）意外放行新元素；
 * 3. setCapacity(newCapacity) 扩容释放出空位时，主动调用 notFull.signalAll() 唤醒阻塞在 put() 的生产者线程。
 */
public class ResizableCapacityLinkedBlockingQueue<E> extends AbstractQueue<E>
        implements BlockingQueue<E>, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 单向链表节点：item 存业务元素，next 指向后继节点 */
    static class Node<E> {
        E item;
        Node<E> next;

        Node(E x) {
            item = x;
        }
    }

    /** 关键改造 1：去掉 final，使用 volatile 保证多线程可见性 */
    @Getter
    private volatile int capacity;

    /**
     * 当前队列中的元素个数。
     * 因为入队和出队分别用两把不同的锁（putLock / takeLock），会并发修改元素数量，
     * 所以 count 必须用线程安全的 AtomicInteger。
     */
    private final AtomicInteger count = new AtomicInteger(0);

    /** 哨兵头节点（head.item 永远为 null，真正的队头元素是 head.next） */
    // 被 transient 修饰的字段，在对象序列化时会被自动跳过（不保存）；反序列化回来时，它会变成该类型的默认值（对象变 null，int 变 0）
    // 敏感数据不想被序列化 比如用户对象里的密码 ｜ 集合类的底层结构不想走默认序列化
    private transient Node<E> head;

    /** 尾节点（last.next 永远为 null；队列为空时 last == head） */
    private transient Node<E> last;

    /** 出队锁（take / poll）及对应的“非空”条件队列 */
    private final ReentrantLock takeLock = new ReentrantLock();
    private final Condition notEmpty = takeLock.newCondition();

    /** 入队锁（put / offer）及对应的“未满”条件队列（与 takeLock 读写分离，提升吞吐） */
    private final ReentrantLock putLock = new ReentrantLock();
    private final Condition notFull = putLock.newCondition();

    public ResizableCapacityLinkedBlockingQueue() {
        // 无参构造 默认最大 -> 无界队列
        this(Integer.MAX_VALUE);
    }

    /**
     * 指定容量的构造方法。
     * 初始化一个哨兵节点作为 head 和 last，避免入队/出队时频繁判空。
     */
    public ResizableCapacityLinkedBlockingQueue(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Queue capacity must be positive: " + capacity);
        }
        this.capacity = capacity;
        this.last = this.head = new Node<>(null);
    }

    /**
     * 关键改造 3：运行时动态调整容量。
     * <p>
     * - 扩容：若扩容前已满（size >= oldCapacity）且扩容后出现空位（newCapacity > size），
     *   主动 signalAll 唤醒所有因满队而阻塞在 put() 的线程；
     * - 缩容：不影响队列里已有存量元素（不会丢任务），后续入队会因 count >= capacity 被拦住，
     *   直到存量被消费到小于新容量后才恢复入队。
     */
    public void setCapacity(int newCapacity) {
        if (newCapacity <= 0) {
            throw new IllegalArgumentException("Queue capacity must be positive: " + newCapacity);
        }
        // final 这个变量赋值一次之后就不能再改了
        final int oldCapacity = this.capacity;
        // 1. 先把 volatile capacity 改成新值，保证其他线程立即可见
        this.capacity = newCapacity;
        final int size = count.get();
        // 2. 只有“扩容前满着、扩容后腾出空位”时，才可能有线程正卡在 notFull.await() 上，需要唤醒它们
        if (newCapacity > size && size >= oldCapacity) {
            signalNotFullAll();
        }
    }

    /** 唤醒一个正在等待“队列非空”的消费者线程（必须先拿到 takeLock 才能操作 notEmpty） */
    private void signalNotEmpty() {
        final ReentrantLock takeLock = this.takeLock;
        takeLock.lock();
        try {
            notEmpty.signal();
        } finally {
            takeLock.unlock();
        }
    }

    /** 唤醒一个正在等待“队列未满”的生产者线程（必须先拿到 putLock 才能操作 notFull） */
    private void signalNotFull() {
        final ReentrantLock putLock = this.putLock;
        putLock.lock();
        try {
            notFull.signal();
        } finally {
            putLock.unlock();
        }
    }

    /** 唤醒所有正在等待“队列未满”的生产者线程（用于扩容或批量清空/抽干队列） */
    private void signalNotFullAll() {
        final ReentrantLock putLock = this.putLock;
        putLock.lock();
        try {
            notFull.signalAll();
        } finally {
            putLock.unlock();
        }
    }

    /**
     * 尾插法入队（调用前必须已持有 putLock）。
     * 先把新节点挂到 last.next，再把 last 指针后移指向新节点。
     */
    private void enqueue(Node<E> node) {
        last = last.next = node;
    }

    /**
     * 头删法出队（调用前必须已持有 takeLock）。
     * 哨兵头节点 h 出局，原来的第一个有效节点 first 晋升为新的哨兵头节点（把它的 item 置 null）。
     */
    private E dequeue() {
        Node<E> h = head;
        Node<E> first = h.next;
        // 让旧哨兵指向自己，断开对后续节点的引用，方便 GC 回收
        h.next = h; // help GC
        head = first;
        E x = first.item;
        // 新的哨兵节点不持有元素，避免内存泄漏
        first.item = null;
        return x;
    }

    /**
     * 同时获取入队锁和出队锁（用于 remove / clear / iterator 等需要遍历整条链表的操作）。
     * 固定加锁顺序：先 putLock 再 takeLock，防止死锁。
     */
    private void fullyLock() {
        putLock.lock();
        takeLock.lock();
    }

    /** 按加锁的逆序释放两把锁：先放 takeLock，再放 putLock */
    private void fullyUnlock() {
        takeLock.unlock();
        putLock.unlock();
    }

    /** 返回当前队列中的元素数量 */
    @Override
    public int size() {
        return count.get();
    }

    /**
     * 返回队列剩余可用容量。
     * 缩容瞬间可能出现 count > capacity，用 Math.max(0, ...) 兜底避免返回负数。
     */
    @Override
    public int remainingCapacity() {
        return Math.max(0, capacity - count.get());
    }

    /**
     * 阻塞入队：如果队列已满则一直等待，直到有空位或当前线程被中断。
     */
    @Override
    public void put(E e) throws InterruptedException {
        Objects.requireNonNull(e);
        final int c;
        final Node<E> node = new Node<>(e);
        final ReentrantLock putLock = this.putLock;
        final AtomicInteger count = this.count;
        // 可中断加锁：等锁期间被 interrupt() 能及时响应抛出 InterruptedException
        putLock.lockInterruptibly();
        try {
            // 关键改造 2：使用 >= 而非 ==，确保缩容后 count > capacity 时依然阻塞
            // 用 while 而非 if，防止虚假唤醒（spurious wakeup）或被唤醒后名额已被别的线程抢走
            while (count.get() >= capacity) {
                notFull.await();
            }
            enqueue(node);
            // c 是入队“之前”的元素个数
            c = count.getAndIncrement();
            // 如果这次入队后队列还没满，顺手接力唤醒下一个等在 notFull 的生产者（级联唤醒）
            if (c + 1 < capacity) {
                notFull.signal();
            }
        } finally {
            putLock.unlock();
        }
        // 如果入队前队列是空的（c == 0），说明可能有消费者正卡在 notEmpty 上，解锁后再去唤醒消费者（避免持双锁死锁）
        if (c == 0) {
            signalNotEmpty();
        }
    }

    /**
     * 带超时的阻塞入队：队满时最多等 timeout，超时仍未入队返回 false，成功返回 true。
     */
    @Override
    public boolean offer(E e, long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(e);
        long nanos = unit.toNanos(timeout);
        final int c;
        final ReentrantLock putLock = this.putLock;
        final AtomicInteger count = this.count;
        putLock.lockInterruptibly();
        try {
            while (count.get() >= capacity) {
                // 剩余等待时间耗尽，直接放弃返回 false
                if (nanos <= 0L) {
                    return false;
                }
                // awaitNanos 返回“剩下的纳秒数”，用于下次循环判断是否真正超时
                nanos = notFull.awaitNanos(nanos);
            }
            enqueue(new Node<>(e));
            c = count.getAndIncrement();
            if (c + 1 < capacity) {
                notFull.signal();
            }
        } finally {
            putLock.unlock();
        }
        if (c == 0) {
            signalNotEmpty();
        }
        return true;
    }

    /**
     * 非阻塞入队：有空位就立刻入队返回 true，满队就立刻返回 false（不等待）。
     * ThreadPoolExecutor.execute() 往队列塞任务时调用的就是这个方法。
     */
    @Override
    public boolean offer(E e) {
        Objects.requireNonNull(e);
        final AtomicInteger count = this.count;
        // 关键改造 2：无锁快速失败——队列已满或缩容超容时直接返回 false，省去加锁开销
        if (count.get() >= capacity) {
            return false;
        }
        final int c;
        final Node<E> node = new Node<>(e);
        final ReentrantLock putLock = this.putLock;
        putLock.lock();
        try {
            // 拿到锁后二次检查（Double-Check），防止刚判断完就被其他生产者塞满
            if (count.get() >= capacity) {
                return false;
            }
            enqueue(node);
            c = count.getAndIncrement();
            if (c + 1 < capacity) {
                notFull.signal();
            }
        } finally {
            putLock.unlock();
        }
        if (c == 0) {
            signalNotEmpty();
        }
        return true;
    }

    /**
     * 阻塞出队：队列为空时一直等待，直到有元素可取或被中断。
     * 线程池的核心工作线程（Worker）默认就是调用 take() 死等新任务。
     */
    @Override
    public E take() throws InterruptedException {
        final E x;
        final int c;
        final AtomicInteger count = this.count;
        final ReentrantLock takeLock = this.takeLock;
        takeLock.lockInterruptibly();
        try {
            // 队列为空就挂起等待，被唤醒后重新检查 count
            while (count.get() == 0) {
                notEmpty.await();
            }
            x = dequeue();
            // c 是出队“之前”的元素个数
            c = count.getAndDecrement();
            // 如果取完这个元素后队列里还有存货（c > 1），接力唤醒下一个消费者
            if (c > 1) {
                notEmpty.signal();
            }
        } finally {
            takeLock.unlock();
        }
        // 消费前满/超容（c >= capacity）且消费后刚腾出空位（c - 1 < capacity）时，解锁后唤醒生产者
        if (c >= capacity && c - 1 < capacity) {
            signalNotFull();
        }
        return x;
    }

    /**
     * 带超时的阻塞出队：队空时最多等 timeout，超时仍无元素返回 null。
     * 线程池的非核心线程（或开启 allowCoreThreadTimeOut 的核心线程）调用的就是它来决定是否空闲回收。
     */
    @Override
    public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        final E x;
        final int c;
        long nanos = unit.toNanos(timeout);
        final AtomicInteger count = this.count;
        final ReentrantLock takeLock = this.takeLock;
        takeLock.lockInterruptibly();
        try {
            while (count.get() == 0) {
                if (nanos <= 0L) {
                    return null;
                }
                nanos = notEmpty.awaitNanos(nanos);
            }
            x = dequeue();
            c = count.getAndDecrement();
            if (c > 1) {
                notEmpty.signal();
            }
        } finally {
            takeLock.unlock();
        }
        if (c >= capacity && c - 1 < capacity) {
            signalNotFull();
        }
        return x;
    }

    /**
     * 非阻塞出队：队空立刻返回 null，不等待。
     */
    @Override
    public E poll() {
        final AtomicInteger count = this.count;
        // 无锁快速失败：队空直接返回 null
        if (count.get() == 0) {
            return null;
        }
        final E x;
        final int c;
        final ReentrantLock takeLock = this.takeLock;
        takeLock.lock();
        try {
            // 拿锁后二次检查
            if (count.get() == 0) {
                return null;
            }
            x = dequeue();
            c = count.getAndDecrement();
            if (c > 1) {
                notEmpty.signal();
            }
        } finally {
            takeLock.unlock();
        }
        if (c >= capacity && c - 1 < capacity) {
            signalNotFull();
        }
        return x;
    }

    /**
     * 只查看队头元素但不移除，队空返回 null。
     */
    @Override
    public E peek() {
        if (count.get() == 0) {
            return null;
        }
        final ReentrantLock takeLock = this.takeLock;
        takeLock.lock();
        try {
            // head 是哨兵节点，真正的队头是 head.next
            Node<E> first = head.next;
            return first == null ? null : first.item;
        } finally {
            takeLock.unlock();
        }
    }

    /**
     * 从队列中删除第一个匹配的元素（需要同时锁住入队和出队，防止遍历时链表结构变化）。
     */
    @Override
    public boolean remove(Object o) {
        if (o == null) {
            return false;
        }
        fullyLock();
        try {
            // trail 指向前驱节点，p 指向当前遍历节点
            for (Node<E> trail = head, p = trail.next; p != null; trail = p, p = p.next) {
                if (o.equals(p.item)) {
                    // 摘除节点 p：清空元素并让前驱直接跳过 p 指向 p.next
                    p.item = null;
                    trail.next = p.next;
                    // 如果删掉的刚好是尾节点，要把 last 回退到前驱 trail
                    if (last == p) {
                        last = trail;
                    }
                    int oldCount = count.getAndDecrement();
                    // 已持有 putLock，若恰好腾出空位可直接唤醒 notFull
                    if (oldCount >= capacity && oldCount - 1 < capacity) {
                        notFull.signal();
                    }
                    return true;
                }
            }
            return false;
        } finally {
            fullyUnlock();
        }
    }

    /**
     * 清空队列中的所有元素，并释放节点引用帮助 GC。
     */
    @Override
    public void clear() {
        fullyLock();
        try {
            // 逐个断开节点连接并清空 item，帮助 GC 回收
            for (Node<E> p, h = head; (p = h.next) != null; h = p) {
                h.next = h;
                p.item = null;
            }
            // 清空后只剩最后一个节点作为空队列的哨兵头尾节点
            head = last;
            // 如果清空前队列是满的/超容的，唤醒所有被阻塞的生产者
            if (count.getAndSet(0) >= capacity) {
                notFull.signalAll();
            }
        } finally {
            fullyUnlock();
        }
    }

    /** 一次性把队列中所有元素转移到目标集合 c 中，返回转移的个数 */
    @Override
    public int drainTo(Collection<? super E> c) {
        return drainTo(c, Integer.MAX_VALUE);
    }

    /**
     * 最多把 maxElements 个元素从队头批量转移到目标集合 c 中（如线程池 shutdownNow() 会调用此方法取出未执行任务）。
     */
    @Override
    public int drainTo(Collection<? super E> c, int maxElements) {
        Objects.requireNonNull(c);
        // 禁止把队列自己倒进自己
        if (c == this) {
            throw new IllegalArgumentException();
        }
        if (maxElements <= 0) {
            return 0;
        }
        boolean signalNotFull = false;
        final ReentrantLock takeLock = this.takeLock;
        takeLock.lock();
        try {
            // 本次实际最多能取走的个数
            int n = Math.min(maxElements, count.get());
            Node<E> h = head;
            int i = 0;
            try {
                while (i < n) {
                    Node<E> p = h.next;
                    c.add(p.item);
                    p.item = null;
                    h.next = h; // help GC
                    h = p;
                    ++i;
                }
                return n;
            } finally {
                // 即使中途 c.add() 抛异常，也要把已经成功转移出去的 i 个节点从队列里正式摘除，保证状态一致
                if (i > 0) {
                    head = h;
                    int oldCount = count.getAndAdd(-i);
                    signalNotFull = (oldCount >= capacity && oldCount - i < capacity);
                }
            }
        } finally {
            takeLock.unlock();
            // 释放 takeLock 后再通知生产者，避免持双锁死锁
            if (signalNotFull) {
                signalNotFullAll();
            }
        }
    }

    /** 返回弱一致性迭代器（遍历期间允许其他线程并发入队/出队，不会抛 ConcurrentModificationException） */
    @Override
    public Iterator<E> iterator() {
        return new Itr();
    }

    /**
     * 队列迭代器：每次推进都会通过 fullyLock() 安全读取下一个仍存活的节点。
     */
    private class Itr implements Iterator<E> {
        /** 下一次 next() 要返回的节点 */
        private Node<E> current;
        /** 上一次 next() 返回过的节点（供 remove() 删除用） */
        private Node<E> lastRet;
        /** 提前缓存 current.item，防止迭代期间该节点被并发消费清空后返回 null */
        private E currentElement;

        Itr() {
            fullyLock();
            try {
                current = head.next;
                if (current != null) {
                    currentElement = current.item;
                }
            } finally {
                fullyUnlock();
            }
        }

        @Override
        public boolean hasNext() {
            return current != null;
        }

        @Override
        public E next() {
            fullyLock();
            try {
                if (current == null) {
                    throw new NoSuchElementException();
                }
                E x = currentElement;
                lastRet = current;
                // 往后找下一个 item 不为 null 的有效节点（跳过已被并发出队/删除的空壳节点）
                Node<E> p = current.next;
                while (p != null && p.item == null) {
                    p = p.next;
                }
                current = p;
                currentElement = (p == null) ? null : p.item;
                return x;
            } finally {
                fullyUnlock();
            }
        }

        @Override
        public void remove() {
            if (lastRet == null) {
                throw new IllegalStateException();
            }
            fullyLock();
            try {
                Node<E> node = lastRet;
                lastRet = null;
                // 从头查找上一次返回的节点并摘除
                for (Node<E> trail = head, p = trail.next; p != null; trail = p, p = p.next) {
                    if (p == node) {
                        p.item = null;
                        trail.next = p.next;
                        if (last == p) {
                            last = trail;
                        }
                        int oldCount = count.getAndDecrement();
                        if (oldCount >= capacity && oldCount - 1 < capacity) {
                            notFull.signal();
                        }
                        break;
                    }
                }
            } finally {
                fullyUnlock();
            }
        }
    }
}

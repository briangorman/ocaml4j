// Port of Are We Fast Yet's Richards (benchmarks/Java/src/Richards.java and richards/),
// derived from Mario Wolczko's Smalltalk version; see ../LICENSE.
package awfy

package richards {
  object RBObject {
    final val IDLER = 0
    final val WORKER = 1
    final val HANDLER_A = 2
    final val HANDLER_B = 3
    final val DEVICE_A = 4
    final val DEVICE_B = 5
    final val NUM_TYPES = 6
    final val DEVICE_PACKET_KIND = 0
    final val WORK_PACKET_KIND = 1
    final val NO_WORK: Packet = null
    final val NO_TASK: TaskControlBlock = null
  }

  abstract class RBObject {
    import RBObject.NO_WORK

    def append(packet: Packet, queueHead: Packet): Packet = {
      packet.link = NO_WORK
      if (NO_WORK eq queueHead) {
        return packet
      }
      var mouse = queueHead
      var link = mouse.link
      while (NO_WORK ne link) {
        mouse = link
        link = mouse.link
      }
      mouse.link = packet
      queueHead
    }
  }

  object Packet {
    final val DATA_SIZE = 4
  }

  final class Packet(var link: Packet, var identity: Int, val kind: Int) extends RBObject {
    var datum = 0
    val data = new Array[Int](Packet.DATA_SIZE)
  }

  final class DeviceTaskDataRecord extends RBObject {
    var pending: Packet = RBObject.NO_WORK
  }

  final class HandlerTaskDataRecord extends RBObject {
    var workIn: Packet = RBObject.NO_WORK
    var deviceIn: Packet = RBObject.NO_WORK

    def deviceInAdd(packet: Packet): Unit = deviceIn = append(packet, deviceIn)
    def workInAdd(packet: Packet): Unit = workIn = append(packet, workIn)
  }

  final class IdleTaskDataRecord extends RBObject {
    var control = 1
    var count = 10000
  }

  final class WorkerTaskDataRecord extends RBObject {
    var destination: Int = RBObject.HANDLER_A
    var count = 0
  }

  object TaskState {
    def createRunning(): TaskState = { val t = new TaskState(); t.running(); t }
    def createWaiting(): TaskState = { val t = new TaskState(); t.waiting(); t }
    def createWaitingWithPacket(): TaskState = { val t = new TaskState(); t.waitingWithPacket(); t }
  }

  class TaskState extends RBObject {
    var packetPending = false
    var taskWaiting = false
    var taskHolding = false

    def packetPendingState(): Unit = {
      packetPending = true
      taskWaiting = false
      taskHolding = false
    }

    def running(): Unit = {
      packetPending = false
      taskWaiting = false
      taskHolding = false
    }

    def waiting(): Unit = {
      packetPending = false
      taskHolding = false
      taskWaiting = true
    }

    def waitingWithPacket(): Unit = {
      taskHolding = false
      taskWaiting = true
      packetPending = true
    }

    def isTaskHoldingOrWaiting: Boolean = taskHolding || (!packetPending && taskWaiting)
    def isWaitingWithPacket: Boolean = packetPending && taskWaiting && !taskHolding
  }

  final class TaskControlBlock(val link: TaskControlBlock, val identity: Int, val priority: Int,
      private var input: Packet, initialState: TaskState, function: (Packet, RBObject) => TaskControlBlock,
      handle: RBObject) extends TaskState {
    import RBObject.NO_WORK

    packetPending = initialState.packetPending
    taskWaiting = initialState.taskWaiting
    taskHolding = initialState.taskHolding

    def addInputAndCheckPriority(packet: Packet, oldTask: TaskControlBlock): TaskControlBlock = {
      if (NO_WORK eq input) {
        input = packet
        packetPending = true
        if (priority > oldTask.priority) {
          return this
        }
      } else {
        input = append(packet, input)
      }
      oldTask
    }

    def runTask(): TaskControlBlock = {
      var message: Packet = null
      if (isWaitingWithPacket) {
        message = input
        input = message.link
        if (NO_WORK eq input) {
          running()
        } else {
          packetPendingState()
        }
      } else {
        message = NO_WORK
      }
      function(message, handle)
    }
  }

  final class Scheduler extends RBObject {
    import RBObject.*

    private var taskList: TaskControlBlock = NO_TASK
    private var currentTask: TaskControlBlock = null
    private var currentTaskIdentity = 0
    private val taskTable = Array.fill[TaskControlBlock](NUM_TYPES)(NO_TASK)
    private var queuePacketCount = 0
    private var holdCount = 0

    def createDevice(identity: Int, priority: Int, workPacket: Packet, state: TaskState): Unit = {
      val data = new DeviceTaskDataRecord()
      createTask(identity, priority, workPacket, state, (workArg: Packet, wordArg: RBObject) => {
        val dataRecord = wordArg.asInstanceOf[DeviceTaskDataRecord]
        var functionWork = workArg
        if (NO_WORK eq functionWork) {
          functionWork = dataRecord.pending
          if (NO_WORK eq functionWork) {
            markWaiting()
          } else {
            dataRecord.pending = NO_WORK
            queuePacket(functionWork)
          }
        } else {
          dataRecord.pending = functionWork
          holdSelf()
        }
      }, data)
    }

    def createHandler(identity: Int, priority: Int, workPacket: Packet, state: TaskState): Unit = {
      val data = new HandlerTaskDataRecord()
      createTask(identity, priority, workPacket, state, (work: Packet, word: RBObject) => {
        val dataRecord = word.asInstanceOf[HandlerTaskDataRecord]
        if (NO_WORK ne work) {
          if (WORK_PACKET_KIND == work.kind) {
            dataRecord.workInAdd(work)
          } else {
            dataRecord.deviceInAdd(work)
          }
        }
        val workPacket = dataRecord.workIn
        if (NO_WORK eq workPacket) {
          markWaiting()
        } else {
          val count = workPacket.datum
          if (count >= Packet.DATA_SIZE) {
            dataRecord.workIn = workPacket.link
            queuePacket(workPacket)
          } else {
            val devicePacket = dataRecord.deviceIn
            if (NO_WORK eq devicePacket) {
              markWaiting()
            } else {
              dataRecord.deviceIn = devicePacket.link
              devicePacket.datum = workPacket.data(count)
              workPacket.datum = count + 1
              queuePacket(devicePacket)
            }
          }
        }
      }, data)
    }

    def createIdler(identity: Int, priority: Int, work: Packet, state: TaskState): Unit = {
      val data = new IdleTaskDataRecord()
      createTask(identity, priority, work, state, (workArg: Packet, wordArg: RBObject) => {
        val dataRecord = wordArg.asInstanceOf[IdleTaskDataRecord]
        dataRecord.count = dataRecord.count - 1
        if (0 == dataRecord.count) {
          holdSelf()
        } else if (0 == (dataRecord.control & 1)) {
          dataRecord.control = dataRecord.control / 2
          release(DEVICE_A)
        } else {
          dataRecord.control = (dataRecord.control / 2) ^ 53256
          release(DEVICE_B)
        }
      }, data)
    }

    def createPacket(link: Packet, identity: Int, kind: Int): Packet = new Packet(link, identity, kind)

    def createTask(identity: Int, priority: Int, work: Packet, state: TaskState,
        aBlock: (Packet, RBObject) => TaskControlBlock, data: RBObject): Unit = {
      val t = new TaskControlBlock(taskList, identity, priority, work, state, aBlock, data)
      taskList = t
      taskTable(identity) = t
    }

    def createWorker(identity: Int, priority: Int, workPacket: Packet, state: TaskState): Unit = {
      val dataRecord = new WorkerTaskDataRecord()
      createTask(identity, priority, workPacket, state, (work: Packet, word: RBObject) => {
        val data = word.asInstanceOf[WorkerTaskDataRecord]
        if (NO_WORK eq work) {
          markWaiting()
        } else {
          data.destination = if (HANDLER_A == data.destination) HANDLER_B else HANDLER_A
          work.identity = data.destination
          work.datum = 0
          var i = 0
          while (i < Packet.DATA_SIZE) {
            data.count = data.count + 1
            if (data.count > 26) {
              data.count = 1
            }
            work.data(i) = 65 + data.count - 1
            i += 1
          }
          queuePacket(work)
        }
      }, dataRecord)
    }

    def start(): Boolean = {
      createIdler(IDLER, 0, NO_WORK, TaskState.createRunning())
      var workQ = createPacket(NO_WORK, WORKER, WORK_PACKET_KIND)
      workQ = createPacket(workQ, WORKER, WORK_PACKET_KIND)
      createWorker(WORKER, 1000, workQ, TaskState.createWaitingWithPacket())
      workQ = createPacket(NO_WORK, DEVICE_A, DEVICE_PACKET_KIND)
      workQ = createPacket(workQ, DEVICE_A, DEVICE_PACKET_KIND)
      workQ = createPacket(workQ, DEVICE_A, DEVICE_PACKET_KIND)
      createHandler(HANDLER_A, 2000, workQ, TaskState.createWaitingWithPacket())
      workQ = createPacket(NO_WORK, DEVICE_B, DEVICE_PACKET_KIND)
      workQ = createPacket(workQ, DEVICE_B, DEVICE_PACKET_KIND)
      workQ = createPacket(workQ, DEVICE_B, DEVICE_PACKET_KIND)
      createHandler(HANDLER_B, 3000, workQ, TaskState.createWaitingWithPacket())
      createDevice(DEVICE_A, 4000, NO_WORK, TaskState.createWaiting())
      createDevice(DEVICE_B, 5000, NO_WORK, TaskState.createWaiting())
      schedule()
      queuePacketCount == 23246 && holdCount == 9297
    }

    def findTask(identity: Int): TaskControlBlock = {
      val t = taskTable(identity)
      if (NO_TASK eq t) {
        throw new RuntimeException("findTask failed")
      }
      t
    }

    def holdSelf(): TaskControlBlock = {
      holdCount = holdCount + 1
      currentTask.taskHolding = true
      currentTask.link
    }

    def queuePacket(packet: Packet): TaskControlBlock = {
      val t = findTask(packet.identity)
      if (NO_TASK eq t) {
        return NO_TASK
      }
      queuePacketCount = queuePacketCount + 1
      packet.link = NO_WORK
      packet.identity = currentTaskIdentity
      t.addInputAndCheckPriority(packet, currentTask)
    }

    def release(identity: Int): TaskControlBlock = {
      val t = findTask(identity)
      if (NO_TASK eq t) {
        return NO_TASK
      }
      t.taskHolding = false
      if (t.priority > currentTask.priority) t else currentTask
    }

    def markWaiting(): TaskControlBlock = {
      currentTask.taskWaiting = true
      currentTask
    }

    def schedule(): Unit = {
      currentTask = taskList
      while (NO_TASK ne currentTask) {
        if (currentTask.isTaskHoldingOrWaiting) {
          currentTask = currentTask.link
        } else {
          currentTaskIdentity = currentTask.identity
          currentTask = currentTask.runTask()
        }
      }
    }
  }
}

final class Richards extends Benchmark {
  override def benchmark(): Any = new richards.Scheduler().start()
  override def verifyResult(result: Any): Boolean = result.asInstanceOf[Boolean]
}

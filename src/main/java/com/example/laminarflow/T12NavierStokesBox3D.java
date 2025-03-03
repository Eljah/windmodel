package com.example.laminarflow;

import edu.uta.futureye.algebra.SparseBlockMatrix;
import edu.uta.futureye.algebra.SparseBlockVector;
import edu.uta.futureye.algebra.SparseVectorHashMap;
import edu.uta.futureye.algebra.intf.SparseVector;
import edu.uta.futureye.algebra.intf.Vector;
import edu.uta.futureye.algebra.solver.SchurComplementStokesSolver;
import edu.uta.futureye.core.Mesh;
import edu.uta.futureye.function.FMath;
import edu.uta.futureye.function.MultiVarFunc;
import edu.uta.futureye.function.Variable;
import edu.uta.futureye.function.basic.FC;
import edu.uta.futureye.function.basic.SpaceVectorFunction;
import edu.uta.futureye.function.basic.Vector2MathFunc;
import edu.uta.futureye.function.intf.VecMathFunc;
import edu.uta.futureye.io.MeshReader2;
import edu.uta.futureye.lib.assembler.AssemblerVector;
import edu.uta.futureye.lib.element.FETrilinearV_ConstantP;
import edu.uta.futureye.lib.element.FiniteElementType;
import edu.uta.futureye.lib.weakform.WeakFormNavierStokes3D;
import edu.uta.futureye.tutorial.Tools;
import edu.uta.futureye.util.DataReader;
import edu.uta.futureye.util.container.ElementList;

public class T12NavierStokesBox3D {
    protected String outputFolder = "NavierStokesBox3D";
    protected String file = "grids/stokes_cavity3d2";

    protected Mesh mesh = null;
    protected Mesh meshOld = null;

    protected WeakFormNavierStokes3D weakForm = new WeakFormNavierStokes3D();
    protected AssemblerVector assembler = null;
    protected VecMathFunc diri = null;
    protected VecMathFunc U = new SpaceVectorFunction(3);

    protected double dt = 0.0001;
    protected double nu = 0.001;
    protected double cylinderRadius = 0.2;
    protected double cylinderCenterX = 0.5;
    protected double cylinderCenterY = 0.5;

    FiniteElementType fe = null;
    int maxNonlinearIter = 30;
    double nonlinearError = 1e-2;
    int maxTimeStep = 1000;

    public void init() {
        MeshReader2 reader = new MeshReader2(file + ".grd");
        mesh = reader.read3DMesh();
        MeshReader2 reader2 = new MeshReader2(file+".grd");
        mesh = reader.read3DMesh();
        meshOld = reader2.read3DMesh();
        mesh.computeNodeBelongsToElements();
        mesh.computeGlobalEdge();

        ElementList eList = mesh.getElementList();
        fe = new FETrilinearV_ConstantP();
        fe.initDOFIndexGenerator(mesh);
        for (int i = 1; i <= eList.size(); i++) {
            fe.assignTo(eList.at(i));
        }

        diri = new SpaceVectorFunction(4);
        diri.set(1, new MultiVarFunc("x", "y", "z") {
            @Override
            public double apply(Variable v) {
                double x = v.get("x");
                double y = v.get("y");
                double z = v.get("z");
                if (Math.sqrt((x - cylinderCenterX) * (x - cylinderCenterX) +
                        (y - cylinderCenterY) * (y - cylinderCenterY)) < cylinderRadius) {
                    return 0.0;
                }
                // Условие для границ X = 0, X = 1, Y = 0, Y = 1
                if (Math.abs(z) < 0.0001 ) {
                    return 0.0; // Ветер на земле стоит
                }
                if (Math.abs(x) < 0.0001 || Math.abs(x - 1.0) < 0.0001 ||
                        Math.abs(y) < 0.0001 || Math.abs(y - 1.0) < 0.0001 || Math.abs(z - 1.0) < 0.0001 ) {
                    return 1.0; // Ветер вправо
                }
                return diri.get(1).apply(v);
            }

            @Override
            public double apply(double... args) {
                double x = args[0];
                double y = args[1];
                double z = args[2];
                if (Math.sqrt((x - cylinderCenterX) * (x - cylinderCenterX) +
                        (y - cylinderCenterY) * (y - cylinderCenterY)) < cylinderRadius) {
                    return 0.0;
                }
                // Условие для границ X = 0, X = 1, Y = 0, Y = 1
                if (Math.abs(z) < 0.0001 ) {
                    return 0.0; // Ветер на земле стоит
                }
                if (Math.abs(x) < 0.0001 || Math.abs(x - 1.0) < 0.0001 ||
                        Math.abs(y) < 0.0001 || Math.abs(y - 1.0) < 0.0001 || Math.abs(z - 1.0) < 0.0001 ) {
                    return 1.0; // Ветер вправо
                }
                return diri.get(1).apply(args);
            }
        });
        diri.set(2, FMath.C0);
        diri.set(3, FMath.C0);
        //diri.set(4, FMath.C0);

        diri.set(4, new MultiVarFunc("x", "y", "z") {
            @Override
            public double apply(Variable v) {
                double x = v.get("x");

                // Фиксируем давление P_in на входе (X=1)
                if (Math.abs(x) < 0.0001) {
                    return 1.0;
                }

                // Устанавливаем давление P_out на выходе (X=0)
                if (Math.abs(x - 1.0) < 0.0001) {
                    return 0.0;
                }

                // Не фиксируем давление в остальных частях, оставляя его свободным
                return Double.NaN;
            }

            @Override
            public double apply(double... args) {
                return Double.NaN;
            }
        });

    }

    public SparseBlockVector nonlinearIter(int time, int iter, SpaceVectorFunction uk) {
       // weakForm.setF(new SpaceVectorFunction(FMath.C0, FMath.C0, FMath.C0));
        weakForm.setParam(FC.c(nu), U, FC.c(1.0 / dt));

        if(time==0)
            weakForm.setF(new SpaceVectorFunction(FMath.C0,FMath.C0,FMath.C0));
        else
            weakForm.setF(new SpaceVectorFunction(
                    uk.get(1).D(dt),
                    uk.get(2).D(dt),
                    uk.get(3).D(dt)
            ));

        assembler = new AssemblerVector(mesh, weakForm, fe);
        assembler.assemble();
        SparseBlockMatrix stiff = assembler.getStiffnessMatrix();
        SparseBlockVector load = assembler.getLoadVector();
        assembler.imposeDirichletCondition(diri);

        SchurComplementStokesSolver solver = new SchurComplementStokesSolver(stiff, load);
        return solver.solve3D();
    }

    public void run(int startTimeStep, int testCaseNo, boolean bSteady) {
        init();
        if(bSteady) startTimeStep=0;
        if (startTimeStep > 0) {
            Vector vecU = DataReader.readVector(String.format("./%s/%s_uvw_final_t%03d.dat",
                    outputFolder, file, startTimeStep), 3);
            Vector vecV = DataReader.readVector(String.format("./%s/%s_uvw_final_t%03d.dat",
                    outputFolder, file, startTimeStep), 4);
            Vector vecW = DataReader.readVector(String.format("./%s/%s_uvw_final_t%03d.dat",
                    outputFolder, file, startTimeStep), 5);
            U.set(1, new Vector2MathFunc(vecU));
            U.set(2, new Vector2MathFunc(vecV));
            U.set(3, new Vector2MathFunc(vecW));
        } else {
            U.set(1, FMath.C1);
            U.set(2, FMath.C0);
            U.set(3, FMath.C0);
        }

        // Учитываем граничные условия и цилиндр
        for (int i = 1; i <= mesh.getNodeList().size(); i++) {
            double x = mesh.getNodeList().at(i).coord(1);
            double y = mesh.getNodeList().at(i).coord(2);
            double z = mesh.getNodeList().at(i).coord(3);
            double r = Math.sqrt((x - cylinderCenterX) * (x - cylinderCenterX) +
                    (y - cylinderCenterY) * (y - cylinderCenterY));

            if (r < cylinderRadius) {
                // Внутри цилиндра скорость всегда нулевая
                U.set(1, FMath.C0);
                U.set(2, FMath.C0);
                U.set(3, FMath.C0);
            }

            if (Math.abs(z) < 0.0001 ) {
                // Граничные условия на X=0, X=1, Y=0, Y=1
                U.set(1, FMath.C0); // Ветер вправо
                U.set(2, FMath.C0);
                U.set(3, FMath.C0);
            }

            if (Math.abs(x) < 0.0001 || Math.abs(x - 1.0) < 0.0001 ||
                    Math.abs(y) < 0.0001 || Math.abs(y - 1.0) < 0.0001  || Math.abs(z - 1.0) < 0.0001) {
                // Граничные условия на X=0, X=1, Y=0, Y=1
                U.set(1, FMath.C1); // Ветер вправо
                U.set(2, FMath.C0);
                U.set(3, FMath.C0);
            }
        }

        SparseBlockVector u = null;
        if(bSteady) System.out.println(">>>>>>>>>>>>>>>>>>>steady");
        SpaceVectorFunction uk = new SpaceVectorFunction(3);
        for(int time=startTimeStep+1;time<this.maxTimeStep;time++) {
            if(!bSteady) System.out.println(">>>>>>>>>>>>>>>>>>>time="+time);

            uk.set(1, U.get(1));
            uk.set(2, U.get(2));
            uk.set(3, U.get(3));
            for(int iter=0;iter<this.maxNonlinearIter;iter++) {
                if(bSteady)
                    u = nonlinearIterSteady(iter, uk);
                else
                    u = nonlinearIter(time, iter, uk);

                //Compute norm of delta_u (not including delta_v)
                int dim = u.getBlock(1).getDim();
                SparseVector delta_u = new SparseVectorHashMap(dim);
                for(int i=1;i<=dim;i++)
                    delta_u.set(i,
                            u.getBlock(1).get(i)-
                                    U.get(1).apply(new Variable().setIndex(i)));

//
                U.set(1, new Vector2MathFunc(u.getBlock(1)));
                U.set(2, new Vector2MathFunc(u.getBlock(2)));
                U.set(3, new Vector2MathFunc(u.getBlock(3)));

                System.out.println("Iter="+iter+" Error Norm2 (||u1_k+1 - u1_k||) = "+delta_u.norm2());

                if(delta_u.norm2() < this.nonlinearError) {
                    String s = "_t%03d";
                    if(bSteady) s = "_steady";

                    Tools.plotVector(mesh, outputFolder, String.format("%s_uvw_final"+s+".dat",file,time),
                            u.getBlock(1), u.getBlock(2), u.getBlock(3));
                    Tools.plotVector(meshOld, outputFolder, String.format("%s_p_final"+s+".dat",file,time),
                            Tools.valueOnElement2Node(mesh,u.getBlock(4)));
                    if(bSteady)
                        return;
                    else
                        break;
                } else {
                    Tools.plotVector(mesh, outputFolder, String.format("%s_uvw%02d_%02d.dat",file,time,iter),
                            u.getBlock(1), u.getBlock(2), u.getBlock(3));
                    Tools.plotVector(meshOld, outputFolder, String.format("%s_p%02d_%02d.dat",file,time,iter),
                            Tools.valueOnElement2Node(mesh, u.getBlock(4)));
                }
            }
        }
    }

    public SparseBlockVector nonlinearIterSteady(int nIter, SpaceVectorFunction uk) {
        //Right hand side(RHS): f = (0,0)'
        weakForm.setF(new SpaceVectorFunction(FMath.C0,FMath.C0,FMath.C0));
        weakForm.setParam(FC.c(nu),U,FMath.C0);

        assembler = new AssemblerVector(mesh, weakForm,fe);
        assembler.assemble();
        SparseBlockMatrix stiff = assembler.getStiffnessMatrix();
        SparseBlockVector load = assembler.getLoadVector();
        assembler.imposeDirichletCondition(diri);

        SchurComplementStokesSolver solver =
                new SchurComplementStokesSolver(stiff,load);
        solver.setCGInit(0.5);
        solver.debug = true;
        return solver.solve3D();

    }

    public static void main(String[] args) {
        T12NavierStokesBox3D NSB = new T12NavierStokesBox3D();
        int startTimeStep = 0;
        if (args.length >= 1) {
            startTimeStep = Integer.parseInt(args[0]);
        }
        NSB.run(startTimeStep, 3, false);
    }
}
